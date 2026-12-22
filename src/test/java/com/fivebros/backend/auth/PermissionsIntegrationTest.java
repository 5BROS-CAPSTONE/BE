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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Permission;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class PermissionsIntegrationTest extends ApiIntegrationTest {

    private static final String PATH = "/api/v1/auth/me/permissions";

    private static final List<String> MANAGER_PERMISSIONS = List.of(
            "area:create", "area:read", "area:update", "audit:read-operations", "drone:read", "uav-profile:read");

    @Test
    void adminReceivesEveryPermissionInAscendingOrder() throws Exception {
        List<String> everyPermission = Arrays.stream(Permission.values())
                .map(Permission::authority)
                .sorted()
                .toList();

        assertPermissions(login(admin), Role.ADMIN, everyPermission);
    }

    @Test
    void managerReceivesExactlyTheManagerPermissions() throws Exception {
        assertPermissions(login(account(Role.MANAGER)), Role.MANAGER, MANAGER_PERMISSIONS);
    }

    @ParameterizedTest
    @EnumSource(
            value = Role.class,
            names = {"CUSTOMER", "OPERATOR"})
    void rolesWithoutInternalPermissionsReceiveAnEmptyList(Role role) throws Exception {
        UserAccount user = role == Role.OPERATOR ? operator : account(role);

        assertPermissions(login(user), role, List.of());
    }

    @Test
    void roleChangeIsVisibleOnTheNextCallWithTheSameToken() throws Exception {
        String token = login(operator);
        assertPermissions(token, Role.OPERATOR, List.of());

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
