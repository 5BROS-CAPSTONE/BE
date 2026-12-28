package com.fivebros.backend.security;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Phần quyền Admin đã thêm hoặc bỏ so với mặc định trong Role (AUTH-11). Mỗi vai trò chỉnh được có sẵn một dòng. */
@Entity
@Table(name = "role_permission_changes")
class RolePermissionChange {

    @Id
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 32)
    private Role role;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false)
    private String[] added;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false)
    private String[] removed;

    private UUID updatedBy;

    private Instant updatedAt;

    @Version
    private Long version;

    protected RolePermissionChange() {}

    /** Quyền đang có hiệu lực. Dòng ghi sai hoặc quyền đã khóa thì bỏ qua, để database không nới được quyền khóa. */
    Set<Permission> effective() {
        Set<Permission> result = EnumSet.noneOf(Permission.class);
        result.addAll(role.permissions());
        Set<Permission> adjustable = PermissionRules.adjustablePermissions(role);
        for (Permission permission : adjustable) {
            if (Arrays.asList(added).contains(permission.authority())) result.add(permission);
            if (Arrays.asList(removed).contains(permission.authority())) result.remove(permission);
        }
        return result;
    }

    void replace(Set<Permission> wanted, UUID actor, Instant now) {
        added = difference(wanted, role.permissions());
        removed = difference(role.permissions(), wanted);
        updatedBy = actor;
        updatedAt = now;
    }

    private static String[] difference(Collection<Permission> from, Collection<Permission> without) {
        return from.stream()
                .filter(permission -> !without.contains(permission))
                .map(Permission::authority)
                .sorted()
                .toArray(String[]::new);
    }

    Role getRole() {
        return role;
    }

    UUID getUpdatedBy() {
        return updatedBy;
    }

    Instant getUpdatedAt() {
        return updatedAt;
    }

    Long getVersion() {
        return version;
    }
}
