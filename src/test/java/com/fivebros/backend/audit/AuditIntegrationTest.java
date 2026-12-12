package com.fivebros.backend.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.account.AccountStatus;
import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class AuditIntegrationTest extends ApiIntegrationTest {

    private static final String NEW_PASSWORD = "Another-Test-Password!";

    @Autowired
    JdbcTemplate jdbc;

    @AfterEach
    void cleanFarms() {
        jdbc.update("DELETE FROM public.fields");
        jdbc.update("DELETE FROM public.farms");
    }

    @Test
    void adminAccountChangesAreLoggedWithActorAndBeforeAfterButNeverPasswords() throws Exception {
        String token = login(admin);
        JsonNode created = read(send(
                        post("/api/v1/users"),
                        token,
                        Map.of(
                                "email",
                                "tech@example.test",
                                "fullName",
                                "Kỹ thuật viên",
                                "password",
                                PASSWORD,
                                "roles",
                                List.of("TECHNICIAN")))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString());
        String id = created.get("id").asString();
        Map<String, Object> lock =
                Map.of("email", "tech@example.test", "fullName", "Kỹ thuật viên", "status", "DISABLED");
        send(put("/api/v1/users/" + id), token, lock).andExpect(status().isOk());
        Map<String, Object> unlock =
                Map.of("email", "tech@example.test", "fullName", "Kỹ thuật viên", "status", "ACTIVE");
        send(put("/api/v1/users/" + id), token, unlock).andExpect(status().isOk());
        send(put("/api/v1/users/" + id + "/roles"), token, Map.of("roles", List.of("EXPERT")))
                .andExpect(status().isOk());
        send(put("/api/v1/users/" + id + "/password"), token, Map.of("password", NEW_PASSWORD))
                .andExpect(status().isOk());

        String raw = list(token, "involving=" + id)
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(raw).doesNotContain(PASSWORD, NEW_PASSWORD, "passwordHash", "$2a$");
        JsonNode page = read(raw);
        assertThat(actions(page)).containsExactly("RESET_PASSWORD", "ASSIGN_ROLES", "UNLOCK", "LOCK", "CREATE");
        JsonNode lockEvent = page.get("items").get(3);
        assertThat(lockEvent.get("actorEmail").asString()).isEqualTo(admin.getEmail());
        assertThat(lockEvent.get("actorRoles").get(0).asString()).isEqualTo("ADMIN");
        assertThat(lockEvent.get("entityType").asString()).isEqualTo("USER_ACCOUNT");
        assertThat(lockEvent.get("entityKey").asString()).isEqualTo(id);
        assertThat(lockEvent.get("before").get("status").asString()).isEqualTo("ACTIVE");
        assertThat(lockEvent.get("after").get("status").asString()).isEqualTo("DISABLED");
        JsonNode roles = page.get("items").get(1);
        assertThat(roles.get("before").get("roles").get(0).asString()).isEqualTo("TECHNICIAN");
        assertThat(roles.get("after").get("roles").get(0).asString()).isEqualTo("EXPERT");
    }

    @Test
    void rejectedOperationLeavesNoLogBecauseItRollsBack() throws Exception {
        String token = login(admin);
        send(
                        post("/api/v1/users"),
                        token,
                        Map.of(
                                "email",
                                operator.getEmail(),
                                "fullName",
                                "Trùng email",
                                "password",
                                PASSWORD,
                                "roles",
                                List.of("OPERATOR")))
                .andExpect(status().isConflict());
        assertThat(actions(read(list(token, "actionCode=CREATE")
                        .andReturn()
                        .getResponse()
                        .getContentAsString())))
                .isEmpty();
    }

    @Test
    void loginLogoutPasswordChangeAndFailedLoginsAreLoggedForEveryRole() throws Exception {
        String operatorToken = login(operator);
        mvc.perform(post("/api/v1/auth/logout").header("Authorization", bearer(operatorToken)))
                .andExpect(status().isNoContent());
        operatorToken = login(operator);
        send(
                        put("/api/v1/auth/password"),
                        operatorToken,
                        Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD))
                .andExpect(status().isNoContent());
        failedLogin(operator.getEmail(), "Wrong-Password-123");
        failedLogin("nobody@example.test", "Wrong-Password-123");

        String token = login(admin);
        JsonNode operatorEvents = read(list(token, "involving=" + operator.getId())
                .andReturn()
                .getResponse()
                .getContentAsString());
        assertThat(actions(operatorEvents))
                .containsExactly("LOGIN_FAILED", "CHANGE_PASSWORD", "LOGIN", "LOGOUT", "LOGIN");
        JsonNode failed = operatorEvents.get("items").get(0);
        assertThat(failed.get("actorId").isNull()).isTrue();
        assertThat(failed.get("reason").asString()).isEqualTo("BAD_CREDENTIALS");
        assertThat(failed.get("after").get("email").asString()).isEqualTo(operator.getEmail());
        assertThat(operatorEvents.get("items").get(2).get("actorEmail").asString())
                .isEqualTo(operator.getEmail());

        JsonNode unknown = read(list(token, "entityKey=nobody@example.test")
                .andReturn()
                .getResponse()
                .getContentAsString());
        assertThat(actions(unknown)).containsExactly("LOGIN_FAILED");
        assertThat(unknown.get("items").get(0).toString()).doesNotContain("Wrong-Password-123");
    }

    @Test
    void disabledAccountLoginIsLoggedWithItsErrorCode() throws Exception {
        UserAccount locked = users.saveAndFlush(new UserAccount(
                "locked@example.test", "Locked", admin.getPasswordHash(), Set.of(Role.MANAGER), clock.instant()));
        locked.changeStatus(AccountStatus.DISABLED, clock.instant());
        users.saveAndFlush(locked);
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("email", locked.getEmail(), "password", PASSWORD))))
                .andExpect(status().is4xxClientError());

        JsonNode events = read(list(login(admin), "involving=" + locked.getId())
                .andReturn()
                .getResponse()
                .getContentAsString());
        assertThat(actions(events)).containsExactly("LOGIN_FAILED");
        assertThat(events.get("items").get(0).get("reason").asString()).isEqualTo("ACCOUNT_DISABLED");
    }

    @Test
    void businessChangesByOtherRolesAreLoggedAndFilterable() throws Exception {
        UserAccount manager = users.saveAndFlush(new UserAccount(
                "manager@example.test", "Manager", admin.getPasswordHash(), Set.of(Role.MANAGER), clock.instant()));
        String managerToken = login(manager);
        JsonNode farm = read(send(post("/api/v1/farms"), managerToken, Map.of("name", "Trang trại A"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString());
        String farmId = farm.get("id").asString();
        send(
                        put("/api/v1/farms/" + farmId),
                        managerToken,
                        Map.of(
                                "name",
                                "Trang trại B",
                                "version",
                                farm.get("version").asLong()))
                .andExpect(status().isOk());

        String token = login(admin);
        JsonNode farmEvents = read(list(token, "entityType=FARM&entityKey=" + farmId)
                .andReturn()
                .getResponse()
                .getContentAsString());
        assertThat(actions(farmEvents)).containsExactly("UPDATE", "CREATE");
        JsonNode update = farmEvents.get("items").get(0);
        assertThat(update.get("actorEmail").asString()).isEqualTo(manager.getEmail());
        assertThat(update.get("actorRoles").get(0).asString()).isEqualTo("MANAGER");
        assertThat(update.get("before").get("name").asString()).isEqualTo("Trang trại A");
        assertThat(update.get("after").get("name").asString()).isEqualTo("Trang trại B");

        assertThat(actions(read(list(token, "search=manager@example&entityType=FARM")
                        .andReturn()
                        .getResponse()
                        .getContentAsString())))
                .containsExactly("UPDATE", "CREATE");
        assertThat(read(list(token, "actorId=" + manager.getId() + "&size=1")
                                .andReturn()
                                .getResponse()
                                .getContentAsString())
                        .get("totalElements")
                        .asLong())
                .isEqualTo(3); // đăng nhập + tạo + sửa
        assertThat(actions(read(list(token, "from=2099-01-01T00:00:00Z")
                        .andReturn()
                        .getResponse()
                        .getContentAsString())))
                .isEmpty();
    }

    @Test
    void onlyAdministratorsReadTheLogAndBadFiltersAreRejected() throws Exception {
        mvc.perform(get("/api/v1/audit-events")).andExpect(status().isUnauthorized());
        list(login(operator), "").andExpect(status().isForbidden());
        UserAccount manager = users.saveAndFlush(new UserAccount(
                "manager@example.test", "Manager", admin.getPasswordHash(), Set.of(Role.MANAGER), clock.instant()));
        list(login(manager), "").andExpect(status().isForbidden());

        String token = login(admin);
        list(token, "size=101").andExpect(status().isBadRequest());
        list(token, "page=-1").andExpect(status().isBadRequest());
        list(token, "actorId=not-a-uuid").andExpect(status().isBadRequest());
        list(token, "from=hom-qua").andExpect(status().isBadRequest());
        list(token, "from=2026-12-12T00:00:00Z&to=2026-12-01T00:00:00Z").andExpect(status().isBadRequest());
    }

    private void failedLogin(String email, String password) throws Exception {
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("email", email, "password", password))))
                .andExpect(status().isUnauthorized());
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String token, Object payload) throws Exception {
        return mvc.perform(request.header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(payload)));
    }

    private ResultActions list(String token, String query) throws Exception {
        return mvc.perform(get("/api/v1/audit-events?" + query).header("Authorization", bearer(token)));
    }

    private static List<String> actions(JsonNode page) {
        List<String> result = new ArrayList<>();
        page.get("items").forEach(item -> result.add(item.get("actionCode").asString()));
        return result;
    }
}
