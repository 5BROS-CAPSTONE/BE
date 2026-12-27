package com.fivebros.backend.security;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/** AUTH-11: quyền nào Admin chỉnh được cho vai trò nào, và quyền nào phải đi kèm quyền khác. */
public final class PermissionRules {

    private static final Set<Role> ADJUSTABLE_ROLES =
            EnumSet.of(Role.MANAGER, Role.EXPERT, Role.OPERATOR, Role.TECHNICIAN);

    /** Giao cho người khác thì họ tự nâng quyền được hoặc xem hết dữ liệu, nên chỉ Admin giữ. */
    private static final Set<Permission> ADMIN_ONLY = EnumSet.of(
            Permission.USER_READ,
            Permission.USER_CREATE,
            Permission.USER_UPDATE,
            Permission.USER_ASSIGN_ROLES,
            Permission.AUDIT_READ,
            Permission.SYSTEM_SETTING_READ,
            Permission.SYSTEM_SETTING_UPDATE);

    /** Con số và điều kiện an toàn bay, chỉ Expert giữ. */
    private static final Set<Permission> EXPERT_ONLY =
            EnumSet.of(Permission.MISSION_TYPE_UPDATE_CAPABILITIES, Permission.OPERATING_CONFIG_UPDATE);

    /** Màn Cánh đồng có thông tin khách hàng, chỉ Manager được xem. */
    private static final Set<Permission> MANAGER_ONLY =
            EnumSet.of(Permission.AREA_READ, Permission.AREA_CREATE, Permission.AREA_UPDATE);

    private PermissionRules() {}

    public static boolean adjustable(Role role) {
        return ADJUSTABLE_ROLES.contains(role);
    }

    /** Các quyền Admin được thêm hoặc bỏ cho vai trò này. */
    public static Set<Permission> adjustablePermissions(Role role) {
        Set<Permission> result = EnumSet.noneOf(Permission.class);
        if (!adjustable(role)) return result;
        for (Permission permission : Permission.values()) {
            if (!ADMIN_ONLY.contains(permission)
                    && !EXPERT_ONLY.contains(permission)
                    && (role == Role.MANAGER || !MANAGER_ONLY.contains(permission))) result.add(permission);
        }
        // Quyền khóa mà vai trò đang giữ thì quyền xem đi kèm cũng không bỏ được.
        role.permissions().stream()
                .filter(permission -> !result.contains(permission))
                .toList()
                .forEach(locked -> required(locked).ifPresent(result::remove));
        return result;
    }

    /** Quyền phải có trước: muốn sửa thì phải xem được; màn drone cần UAV Profile, màn pin cần drone. */
    public static Optional<Permission> required(Permission permission) {
        return switch (permission) {
            case DRONE_READ -> Optional.of(Permission.UAV_PROFILE_READ);
            case BATTERY_READ -> Optional.of(Permission.DRONE_READ);
            case AUDIT_READ_OPERATIONS -> Optional.empty();
            default -> {
                String read = permission.authority().split(":")[0] + ":read";
                yield Arrays.stream(Permission.values())
                        .filter(other ->
                                other != permission && other.authority().equals(read))
                        .findFirst();
            }
        };
    }
}
