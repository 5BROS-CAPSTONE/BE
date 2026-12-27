package com.fivebros.backend.security;

import java.time.Clock;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.account.UserAccountRepository;
import com.fivebros.backend.audit.AuditCodes.Action;
import com.fivebros.backend.audit.AuditCodes.Entity;
import com.fivebros.backend.audit.AuditService;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.security.dto.RoleResponse;
import com.fivebros.backend.security.dto.UpdateRolePermissionsRequest;
import com.fivebros.backend.security.dto.UpdateRolePermissionsRequest.RolePermissions;

/** Quyền đang có hiệu lực của từng vai trò. Đọc database mỗi lần, nên Admin lưu xong là áp dụng ngay. */
@Service
@Transactional(readOnly = true)
public class RolePermissionService {

    private final RolePermissionChangeRepository changes;
    private final UserAccountRepository users;
    private final AuditService audit;
    private final Clock clock;

    public RolePermissionService(
            RolePermissionChangeRepository changes, UserAccountRepository users, AuditService audit, Clock clock) {
        this.changes = changes;
        this.users = users;
        this.audit = audit;
        this.clock = clock;
    }

    public Set<Permission> permissionsOf(Role role) {
        return PermissionRules.adjustable(role) ? row(role).effective() : role.permissions();
    }

    public List<RoleResponse> list() {
        Map<Role, RolePermissionChange> rows = changes.findAll().stream()
                .collect(Collectors.toMap(RolePermissionChange::getRole, Function.identity()));
        return Arrays.stream(Role.values())
                .map(role -> describe(role, rows.get(role)))
                .toList();
    }

    /** Lưu cả bảng quyền trong một lần: hoặc áp dụng hết, hoặc không đổi gì. */
    @Transactional
    public List<RoleResponse> update(UUID actor, UpdateRolePermissionsRequest request) {
        Set<Role> seen = new HashSet<>();
        boolean changed = false;
        for (RolePermissions item : request.roles()) {
            Role role = item.role();
            if (!PermissionRules.adjustable(role) || !seen.add(role)) {
                throw badRequest("ROLE_NOT_ADJUSTABLE", "Permissions of this role cannot be changed");
            }
            RolePermissionChange row = row(role);
            if (!item.version().equals(row.getVersion())) {
                throw new ApiException(
                        HttpStatus.CONFLICT, "VERSION_CONFLICT", "Data has changed; reload before updating");
            }
            Set<Permission> before = row.effective();
            Set<Permission> wanted = parse(item.permissions());
            if (wanted.equals(before)) continue;
            check(role, before, wanted);
            row.replace(wanted, actor, clock.instant());
            changed = true;
            audit.record(
                    actor,
                    Entity.ROLE,
                    role.name(),
                    Action.UPDATE,
                    Map.of("permissions", codes(before)),
                    Map.of("permissions", codes(wanted)),
                    request.reason().strip());
        }
        if (!changed) throw badRequest("NO_CHANGES", "Nothing to save");
        changes.flush();
        return list();
    }

    private static void check(Role role, Set<Permission> before, Set<Permission> wanted) {
        Set<Permission> adjustable = PermissionRules.adjustablePermissions(role);
        for (Permission permission : Permission.values()) {
            if (before.contains(permission) != wanted.contains(permission) && !adjustable.contains(permission)) {
                throw badRequest("PERMISSION_LOCKED", "This permission cannot be changed for this role");
            }
        }
        for (Permission permission : wanted) {
            if (PermissionRules.required(permission)
                    .filter(needed -> !wanted.contains(needed))
                    .isPresent()) {
                throw badRequest("PERMISSION_DEPENDENCY", "A permission needs another permission that is missing");
            }
        }
    }

    private static Set<Permission> parse(List<String> codes) {
        Set<Permission> result = EnumSet.noneOf(Permission.class);
        for (String code : codes) {
            result.add(Arrays.stream(Permission.values())
                    .filter(permission -> permission.authority().equals(code))
                    .findFirst()
                    .orElseThrow(() -> badRequest("UNKNOWN_PERMISSION", "Unknown permission")));
        }
        return result;
    }

    private RoleResponse describe(Role role, RolePermissionChange row) {
        if (row == null) {
            return new RoleResponse(
                    role,
                    role.label(),
                    codes(role.permissions()),
                    codes(role.permissions()),
                    List.of(),
                    null,
                    null,
                    null);
        }
        String updatedByName = row.getUpdatedBy() == null
                ? null
                : users.findById(row.getUpdatedBy())
                        .map(UserAccount::getFullName)
                        .orElse(null);
        return new RoleResponse(
                role,
                role.label(),
                codes(row.effective()),
                codes(role.permissions()),
                codes(PermissionRules.adjustablePermissions(role)),
                updatedByName,
                row.getUpdatedAt(),
                row.getVersion());
    }

    private RolePermissionChange row(Role role) {
        return changes.findById(role)
                .orElseThrow(() -> new IllegalStateException("role_permission_changes has no row for " + role));
    }

    private static List<String> codes(Collection<Permission> permissions) {
        return permissions.stream().map(Permission::authority).sorted().toList();
    }

    private static ApiException badRequest(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }
}
