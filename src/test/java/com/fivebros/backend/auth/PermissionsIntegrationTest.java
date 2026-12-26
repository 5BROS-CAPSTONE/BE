package com.fivebros.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Permission;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class PermissionsIntegrationTest extends ApiIntegrationTest {

    private static final String PATH = "/api/v1/auth/me/permissions";

    private static final List<String> MANAGER_PERMISSIONS = List.of(
            "area:create",
            "area:read",
            "area:update",
            "audit:read-operations",
            "drone:read",
            "mission-type:read",
            "operating-config:read",
            "uav-profile:read",
            "weather:read");

    @Test
    void adminReceivesEveryPermissionExceptExpertConfigAndFleetWrites() throws Exception {
        Set<Permission> withheld = Set.of(
                Permission.MISSION_TYPE_UPDATE_CAPABILITIES,
                Permission.OPERATING_CONFIG_UPDATE,
                Permission.UAV_PROFILE_CREATE,
                Permission.UAV_PROFILE_UPDATE,
                Permission.UAV_PROFILE_RETIRE,
                Permission.DRONE_CREATE,
                Permission.DRONE_UPDATE,
                Permission.BATTERY_CREATE,
                Permission.BATTERY_UPDATE,
                Permission.WEATHER_READ);
        List<String> everyPermission = Arrays.stream(Permission.values())
                .filter(permission -> !withheld.contains(permission))
                .map(Permission::authority)
                .sorted()
                .toList();

        assertPermissions(login(admin), Role.ADMIN, everyPermission);
    }

    @Test
    void managerReceivesExactlyTheManagerPermissions() throws Exception {
        assertPermissions(login(account(Role.MANAGER)), Role.MANAGER, MANAGER_PERMISSIONS);
    }

    @Test
    void expertAndTechnicianBothManageUavProfilesButOnlyTechnicianManagesDrones() throws Exception {
        assertPermissions(
                login(account(Role.EXPERT)),
                Role.EXPERT,
                List.of(
                        "mission-type:read",
                        "mission-type:update-capabilities",
                        "operating-config:read",
                        "operating-config:update",
                        "uav-profile:create",
                        "uav-profile:read",
                        "uav-profile:retire",
                        "uav-profile:update",
                        "weather:read"));
        assertPermissions(
                login(account(Role.TECHNICIAN)),
                Role.TECHNICIAN,
                List.of(
                        "battery:create",
                        "battery:read",
                        "battery:update",
                        "drone:create",
                        "drone:read",
                        "drone:update",
                        "operating-config:read",
                        "uav-profile:create",
                        "uav-profile:read",
                        "uav-profile:retire",
                        "uav-profile:update"));
    }

    @Test
    void customerWithoutInternalPermissionsReceivesAnEmptyList() throws Exception {
        assertPermissions(login(account(Role.CUSTOMER)), Role.CUSTOMER, List.of());
    }

    @Test
    void operatorOnlyReadsTheOperatingConfigAndWeather() throws Exception {
        assertPermissions(login(operator), Role.OPERATOR, List.of("operating-config:read", "weather:read"));
    }

    @Test
    void roleChangeIsVisibleOnTheNextCallWithTheSameToken() throws Exception {
        String token = login(operator);
        assertPermissions(token, Role.OPERATOR, List.of("operating-config:read", "weather:read"));

        mvc.perform(put("/api/v1/users/" + operator.getId() + "/roles")
                        .header("Authorization", bearer(login(admin)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("roles", List.of("MANAGER")))))
                .andExpect(status().isOk());

        assertPermissions(token, Role.MANAGER, MANAGER_PERMISSIONS);
    }

    @Test
    void requestWithoutTokenIsUnauthorized() throws Exception {
        mvc.perform(get(PATH))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void tokenOfALoggedOutSessionIsUnauthorized() throws Exception {
        String token = login(admin);
        mvc.perform(post("/api/v1/auth/logout").header("Authorization", bearer(token)))
                .andExpect(status().isNoContent());

        mvc.perform(get(PATH).header("Authorization", bearer(token))).andExpect(status().isUnauthorized());
    }

    private UserAccount account(Role role) {
        return users.saveAndFlush(new UserAccount(
                role.name().toLowerCase() + "@example.test",
                role.label(),
                passwords.encode(PASSWORD),
                Set.of(role),
                clock.instant()));
    }

    private void assertPermissions(String token, Role role, List<String> permissions) throws Exception {
        String response = mvc.perform(get(PATH).header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        JsonNode result = read(response);
        assertThat(result.get("role").asString()).isEqualTo(role.name());
        assertThat(result.get("permissions").isArray()).isTrue();
        List<String> actual = result.get("permissions")
                .valueStream()
                .map(value -> value.asString())
                .toList();
        assertThat(actual).containsExactlyElementsOf(permissions);
    }
}
