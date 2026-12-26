package com.fivebros.backend.security;

import java.util.EnumSet;
import java.util.Set;

public enum Role {
    /** Nhóm chốt 24/12/2026: Admin chỉ xem UAV Profile, drone và pin; thêm, sửa, ngưng là việc của đội kỹ thuật. */
    ADMIN(
            "System Administrator",
            EnumSet.complementOf(EnumSet.of(
                    Permission.MISSION_TYPE_UPDATE_CAPABILITIES,
                    Permission.OPERATING_CONFIG_UPDATE,
                    Permission.UAV_PROFILE_CREATE,
                    Permission.UAV_PROFILE_UPDATE,
                    Permission.UAV_PROFILE_RETIRE,
                    Permission.DRONE_CREATE,
                    Permission.DRONE_UPDATE,
                    Permission.BATTERY_CREATE,
                    Permission.BATTERY_UPDATE,
                    Permission.WEATHER_READ))),
    MANAGER(
            "Mission Manager",
            Set.of(
                    Permission.AREA_READ,
                    Permission.AREA_CREATE,
                    Permission.AREA_UPDATE,
                    Permission.UAV_PROFILE_READ,
                    Permission.DRONE_READ,
                    Permission.MISSION_TYPE_READ,
                    Permission.OPERATING_CONFIG_READ,
                    Permission.AUDIT_READ_OPERATIONS,
                    Permission.WEATHER_READ)),
    EXPERT(
            "Domain & Safety Expert",
            Set.of(
                    Permission.UAV_PROFILE_READ,
                    Permission.UAV_PROFILE_CREATE,
                    Permission.UAV_PROFILE_UPDATE,
                    Permission.UAV_PROFILE_RETIRE,
                    Permission.MISSION_TYPE_READ,
                    Permission.MISSION_TYPE_UPDATE_CAPABILITIES,
                    Permission.OPERATING_CONFIG_READ,
                    Permission.OPERATING_CONFIG_UPDATE,
                    Permission.WEATHER_READ)),
    OPERATOR("Drone Operator / Pilot", Set.of(Permission.OPERATING_CONFIG_READ, Permission.WEATHER_READ)),
    TECHNICIAN(
            "Maintenance Technician",
            Set.of(
                    Permission.UAV_PROFILE_READ,
                    Permission.UAV_PROFILE_CREATE,
                    Permission.UAV_PROFILE_UPDATE,
                    Permission.UAV_PROFILE_RETIRE,
                    Permission.DRONE_READ,
                    Permission.DRONE_CREATE,
                    Permission.DRONE_UPDATE,
                    Permission.BATTERY_READ,
                    Permission.BATTERY_CREATE,
                    Permission.BATTERY_UPDATE,
                    Permission.OPERATING_CONFIG_READ)),
    /**
     * Khách hàng của dịch vụ phun. Không có permission nội bộ nào: chỉ xem và sửa dữ liệu của chính mình
     * (hồ sơ, cánh đồng của mình, phiếu yêu cầu), kiểm tra theo quyền sở hữu ở từng API chứ không theo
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
