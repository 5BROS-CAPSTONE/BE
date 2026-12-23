package com.fivebros.backend.security;

import java.util.Set;

public enum Role {
    ADMIN("System Administrator", Set.of(Permission.values())),
    MANAGER(
            "Mission Manager",
            Set.of(
                    Permission.AREA_READ,
                    Permission.AREA_CREATE,
                    Permission.AREA_UPDATE,
                    Permission.UAV_PROFILE_READ,
                    Permission.DRONE_READ,
                    Permission.AUDIT_READ_OPERATIONS)),
    EXPERT("Domain & Safety Expert", Set.of(Permission.UAV_PROFILE_READ)),
    OPERATOR("Drone Operator / Pilot", Set.of()),
    TECHNICIAN(
            "Maintenance Technician",
            Set.of(
                    Permission.UAV_PROFILE_READ,
                    Permission.UAV_PROFILE_CREATE,
                    Permission.UAV_PROFILE_UPDATE,
                    Permission.UAV_PROFILE_RETIRE,
                    Permission.DRONE_READ,
                    Permission.DRONE_CREATE,
                    Permission.DRONE_UPDATE)),
    /**
     * Khách hàng của dịch vụ phun. Không có permission nội bộ nào: chỉ xem và sửa dữ liệu của chính mình
     * (hồ sơ, trang trại được gán, phiếu yêu cầu), kiểm tra theo quyền sở hữu ở từng API chứ không theo
     * permission chung.
     */
    CUSTOMER("Customer", Set.of());

    private final String label;
    private final Set<Permission> permissions;

    Role(String label, Set<Permission> permissions) {
        this.label = label;
        this.permissions = permissions;
    }

    public String label() {
        return label;
    }

    public Set<Permission> permissions() {
        return permissions;
    }
}
