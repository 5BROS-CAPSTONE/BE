package com.fivebros.backend.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PermissionRulesTest {

    @ParameterizedTest
    @EnumSource(Role.class)
    void theDefaultPermissionsOfEveryRoleSatisfyTheirOwnDependencies(Role role) {
        for (Permission permission : role.permissions()) {
            PermissionRules.required(permission)
                    .ifPresent(needed -> assertThat(role.permissions()).contains(needed));
        }
    }

    @Test
    void adminAndCustomerAreLocked() {
        assertThat(PermissionRules.adjustablePermissions(Role.ADMIN)).isEmpty();
        assertThat(PermissionRules.adjustablePermissions(Role.CUSTOMER)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(
            value = Role.class,
            names = {"MANAGER", "EXPERT", "OPERATOR", "TECHNICIAN"})
    void accountSystemAndSafetyPermissionsAreNeverAdjustable(Role role) {
        assertThat(PermissionRules.adjustablePermissions(role))
                .doesNotContain(
                        Permission.USER_READ,
                        Permission.USER_CREATE,
                        Permission.USER_UPDATE,
                        Permission.USER_ASSIGN_ROLES,
                        Permission.AUDIT_READ,
                        Permission.SYSTEM_SETTING_READ,
                        Permission.SYSTEM_SETTING_UPDATE,
                        Permission.MISSION_TYPE_UPDATE_CAPABILITIES,
                        Permission.OPERATING_CONFIG_UPDATE)
                .contains(Permission.DRONE_READ, Permission.BATTERY_UPDATE, Permission.WEATHER_READ);
    }

    @Test
    void onlyManagerCanBeGivenFieldsBecauseTheyShowCustomerData() {
        assertThat(PermissionRules.adjustablePermissions(Role.MANAGER))
                .contains(Permission.AREA_READ, Permission.AREA_CREATE, Permission.AREA_UPDATE);
        assertThat(PermissionRules.adjustablePermissions(Role.EXPERT)).doesNotContain(Permission.AREA_READ);
    }

    @Test
    void expertKeepsTheReadPermissionsThatTheSafetyPermissionsNeed() {
        assertThat(PermissionRules.adjustablePermissions(Role.EXPERT))
                .doesNotContain(Permission.MISSION_TYPE_READ, Permission.OPERATING_CONFIG_READ);
        assertThat(PermissionRules.adjustablePermissions(Role.MANAGER))
                .contains(Permission.MISSION_TYPE_READ, Permission.OPERATING_CONFIG_READ);
    }
}
