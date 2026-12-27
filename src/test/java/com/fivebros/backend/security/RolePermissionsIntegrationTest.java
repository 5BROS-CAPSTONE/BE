package com.fivebros.backend.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.support.ApiIntegrationTest;

class RolePermissionsIntegrationTest extends ApiIntegrationTest {

    private static final String PATH = "/api/v1/roles/permissions";

    @Autowired
    JdbcTemplate jdbc;

    /** Các test khác dùng chung database nên phải trả về quyền mặc định. */
    @AfterEach
    void restoreDefaults() {
        jdbc.update("UPDATE public.role_permission_changes"
                + " SET added = '{}', removed = '{}', updated_by = NULL, updated_at = NULL");
    }

    @Test
    void untouchedRolesKeepTheirDefaultPermissions() throws Exception {
        for (JsonNode role : roles(login(admin))) {
            assertThat(strings(role.get("permissions"))).isEqualTo(strings(role.get("defaultPermissions")));
            boolean locked =
                    Set.of("ADMIN", "CUSTOMER").contains(role.get("name").asString());
            assertThat(role.get("adjustablePermissions").isEmpty()).isEqualTo(locked);
            assertThat(role.get("version").isNull()).isEqualTo(locked);
        }
    }

    @Test
    void grantingAndRevokingApplyToTheNextCallOfASignedInUser() throws Exception {
        String token = login(admin);
        String operatorToken = login(operator);
        call(operatorToken, "/api/v1/drones", 403);

        save(token, change(token, "OPERATOR", List.of("uav-profile:read", "drone:read"), List.of("weather:read")))
                .andExpect(status().isOk());

        call(operatorToken, "/api/v1/drones", 200);
        call(operatorToken, "/api/v1/weather/fields", 403);
        mvc.perform(get("/api/v1/auth/me/permissions").header("Authorization", bearer(operatorToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.permissions.length()").value(3))
                .andExpect(jsonPath("$.permissions[0]").value("drone:read"));
        JsonNode saved = role(token, "OPERATOR");
        assertThat(saved.get("updatedByName").asString()).isEqualTo("Administrator");
        assertThat(strings(saved.get("defaultPermissions"))).containsExactly("operating-config:read", "weather:read");
    }

    @Test
    void managerWithoutTheFieldPermissionCanNoLongerOpenOrCreateFields() throws Exception {
        String token = login(admin);
        String manager = login(account(Role.MANAGER));
        call(manager, "/api/v1/fields", 200);

        save(token, change(token, "MANAGER", List.of(), List.of("area:create", "area:update")))
                .andExpect(status().isOk());
        call(manager, "/api/v1/fields", 200);
        mvc.perform(put("/api/v1/fields/" + admin.getId())
                        .header("Authorization", bearer(manager))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("name", "x", "version", 0, "reason", "x"))))
                .andExpect(status().isForbidden());

        save(token, change(token, "MANAGER", List.of(), List.of("area:read"))).andExpect(status().isOk());
        call(manager, "/api/v1/fields", 403);
    }

    @Test
    void savingWritesOneAuditRowPerChangedRole() throws Exception {
        String token = login(admin);
        Map<String, Object> expert = change(token, "EXPERT", List.of("drone:read"), List.of());
        Map<String, Object> manager = change(token, "MANAGER", List.of(), List.of());
        save(token, List.of(expert, manager), " Expert cần xem drone ").andExpect(status().isOk());

        List<Map<String, Object>> events =
                jdbc.queryForList("SELECT entity_key, actor_id, action_code, reason, before_data::text AS before,"
                        + " after_data::text AS after FROM public.audit_events WHERE entity_type = 'ROLE'");
        assertThat(events).hasSize(1);
        assertThat(events.getFirst())
                .containsEntry("entity_key", "EXPERT")
                .containsEntry("actor_id", admin.getId())
                .containsEntry("action_code", "UPDATE")
                .containsEntry("reason", "Expert cần xem drone");
        assertThat((String) events.getFirst().get("before")).doesNotContain("drone:read");
        assertThat((String) events.getFirst().get("after")).contains("drone:read");
    }

    @Test
    void lockedRolesAndLockedPermissionsAreRejected() throws Exception {
        String token = login(admin);
        for (String locked : List.of("ADMIN", "CUSTOMER")) {
            rejected(token, Map.of("role", locked, "permissions", List.of(), "version", 0), "ROLE_NOT_ADJUSTABLE");
        }
        for (String permission : List.of(
                "user:read",
                "user:assign-roles",
                "audit:read",
                "system-setting:read",
                "operating-config:update",
                "area:read")) {
            rejected(token, change(token, "OPERATOR", List.of(permission), List.of()), "PERMISSION_LOCKED");
        }
        rejected(token, change(token, "EXPERT", List.of(), List.of("operating-config:update")), "PERMISSION_LOCKED");
        rejected(token, change(token, "EXPERT", List.of(), List.of("operating-config:read")), "PERMISSION_LOCKED");
        rejected(token, change(token, "OPERATOR", List.of("drone:fly"), List.of()), "UNKNOWN_PERMISSION");
    }

    @Test
    void aPermissionWithoutTheOneItNeedsIsRejected() throws Exception {
        String token = login(admin);
        rejected(token, change(token, "OPERATOR", List.of("drone:read"), List.of()), "PERMISSION_DEPENDENCY");
        rejected(token, change(token, "TECHNICIAN", List.of(), List.of("battery:read")), "PERMISSION_DEPENDENCY");
        rejected(token, change(token, "TECHNICIAN", List.of(), List.of("uav-profile:read")), "PERMISSION_DEPENDENCY");
    }

    @Test
    void oneWrongRoleLeavesEveryRoleUnchanged() throws Exception {
        String token = login(admin);
        Map<String, Object> good = change(token, "MANAGER", List.of(), List.of("weather:read"));
        Map<String, Object> wrong = change(token, "OPERATOR", List.of("user:read"), List.of());
        save(token, List.of(good, wrong), "x").andExpect(status().isBadRequest());

        assertThat(strings(role(token, "MANAGER").get("permissions"))).contains("weather:read");
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM public.audit_events WHERE entity_type = 'ROLE'", Integer.class))
                .isZero();
    }

    @Test
    void aStaleVersionIsRejectedSoTwoAdminsDoNotOverwriteEachOther() throws Exception {
        String token = login(admin);
        Map<String, Object> stale = change(token, "MANAGER", List.of(), List.of("audit:read-operations"));
        save(token, change(token, "MANAGER", List.of(), List.of("weather:read")))
                .andExpect(status().isOk());

        save(token, stale)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        assertThat(strings(role(token, "MANAGER").get("permissions"))).contains("audit:read-operations");
    }

    @Test
    void savingNeedsAReasonAndARealChange() throws Exception {
        String token = login(admin);
        rejected(token, change(token, "MANAGER", List.of(), List.of()), "NO_CHANGES");
        save(token, List.of(change(token, "MANAGER", List.of(), List.of("weather:read"))), " ")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = "ADMIN", mode = EnumSource.Mode.EXCLUDE)
    void onlyAdminCanChangePermissions(Role role) throws Exception {
        String token = login(account(role));
        save(token, Map.of("role", "OPERATOR", "permissions", List.of(), "version", 0))
                .andExpect(status().isForbidden());
    }

    @Test
    void changingPermissionsRequiresSigningIn() throws Exception {
        mvc.perform(put(PATH).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aLockedPermissionWrittenStraightIntoTheDatabaseHasNoEffect() throws Exception {
        jdbc.update("UPDATE public.role_permission_changes SET added = '{user:read,no-such:thing}'"
                + " WHERE role = 'OPERATOR'");
        call(login(operator), "/api/v1/users", 403);
        assertThat(strings(role(login(admin), "OPERATOR").get("permissions"))).doesNotContain("user:read");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO public.role_permission_changes (role) VALUES ('ADMIN')"))
                .isInstanceOf(DataAccessException.class);
    }

    private UserAccount account(Role role) {
        return users.saveAndFlush(new UserAccount(
                "permissions-" + role.name().toLowerCase() + "@example.test",
                role.label(),
                passwords.encode(PASSWORD),
                Set.of(role),
                clock.instant()));
    }

    private void call(String token, String path, int expected) throws Exception {
        mvc.perform(get(path).header("Authorization", bearer(token))).andExpect(status().is(expected));
    }

    private void rejected(String token, Map<String, Object> change, String code) throws Exception {
        save(token, change)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(code));
    }

    private Map<String, Object> change(String token, String name, List<String> add, List<String> remove)
            throws Exception {
        JsonNode current = role(token, name);
        List<String> permissions = new ArrayList<>(strings(current.get("permissions")));
        permissions.addAll(add);
        permissions.removeAll(remove);
        return Map.of(
                "role",
                name,
                "permissions",
                permissions,
                "version",
                current.get("version").asLong());
    }

    private ResultActions save(String token, Map<String, Object> change) throws Exception {
        return save(token, List.of(change), "Thử");
    }

    private ResultActions save(String token, List<Map<String, Object>> roles, String reason) throws Exception {
        return mvc.perform(put(PATH)
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("roles", roles, "reason", reason))));
    }

    private JsonNode roles(String token) throws Exception {
        return read(mvc.perform(get("/api/v1/roles").header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    private JsonNode role(String token, String name) throws Exception {
        return roles(token)
                .valueStream()
                .filter(role -> role.get("name").asString().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private List<String> strings(JsonNode values) {
        return values.valueStream().map(JsonNode::asString).toList();
    }
}
