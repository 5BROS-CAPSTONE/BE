package com.fivebros.backend.security;

public enum Permission {
    USER_READ("user:read"),
    USER_CREATE("user:create"),
    USER_UPDATE("user:update"),
    USER_ASSIGN_ROLES("user:assign-roles"),
    AREA_READ("area:read"),
    AREA_CREATE("area:create"),
    AREA_UPDATE("area:update"),
    UAV_PROFILE_READ("uav-profile:read"),
    UAV_PROFILE_CREATE("uav-profile:create"),
    UAV_PROFILE_UPDATE("uav-profile:update"),
    UAV_PROFILE_RETIRE("uav-profile:retire"),
    DRONE_READ("drone:read"),
    DRONE_CREATE("drone:create"),
    DRONE_UPDATE("drone:update"),
    BATTERY_READ("battery:read"),
    BATTERY_CREATE("battery:create"),
    BATTERY_UPDATE("battery:update"),
    /** Xem nhật ký thao tác toàn hệ thống (AUTH-05). Chỉ ADMIN có, qua Permission.values(). */
    AUDIT_READ("audit:read"),
    /** Xem nhật ký nghiệp vụ: không gồm đăng nhập, tài khoản và hồ sơ khách hàng. */
    AUDIT_READ_OPERATIONS("audit:read-operations"),
    MISSION_TYPE_READ("mission-type:read"),
    MISSION_TYPE_CREATE("mission-type:create"),
    MISSION_TYPE_UPDATE("mission-type:update"),
    /** Năng lực drone cần có (CFG-02). Chỉ EXPERT có, kể cả ADMIN cũng chỉ xem. */
    MISSION_TYPE_UPDATE_CAPABILITIES("mission-type:update-capabilities"),
    OPERATING_CONFIG_READ("operating-config:read"),
    /** Con số an toàn bay (CFG-03). Chỉ EXPERT có, kể cả ADMIN cũng chỉ xem. */
    OPERATING_CONFIG_UPDATE("operating-config:update"),
    /** Cấu hình của phần mềm (CFG-04). Chỉ ADMIN có, qua Permission.values(). */
    SYSTEM_SETTING_READ("system-setting:read"),
    SYSTEM_SETTING_UPDATE("system-setting:update"),
    /** Xem thời tiết của mọi cánh đồng (S4). Khách hàng không cần quyền này, họ chỉ xem cánh đồng của mình. */
    WEATHER_READ("weather:read");

    private final String authority;

    Permission(String authority) {
        this.authority = authority;
    }

    public String authority() {
        return authority;
    }
}
