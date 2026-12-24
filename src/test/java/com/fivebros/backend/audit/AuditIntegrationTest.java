package com.fivebros.backend.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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

    @Autowired
    AuditService audit;

    @AfterEach
    void cleanFields() {
        jdbc.update("DELETE FROM public.fields");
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
        Map<String, Object> lock = Map.of(
                "email",
                "tech@example.test",
                "fullName",
                "Kỹ thuật viên",
                "status",
                "DISABLED",
                "reason",
                " Nghỉ việc ");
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
        assertThat(lockEvent.get("reason").asString()).isEqualTo("Nghỉ việc");
        assertThat(page.get("items").get(2).get("reason").isNull()).isTrue();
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
        JsonNode field = read(createField(managerToken, "Cánh đồng A")
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("field");
        String fieldId = field.get("id").asString();
        send(
                        put("/api/v1/fields/" + fieldId),
                        managerToken,
                        Map.of(
                                "name",
                                "Cánh đồng B",
                                "version",
                                field.get("version").asLong(),
                                "reason",
                                "Test update"))
                .andExpect(status().isOk());

        String token = login(admin);
        JsonNode fieldEvents = read(list(token, "entityType=FIELD&entityKey=" + fieldId)
                .andReturn()
                .getResponse()
                .getContentAsString());
        assertThat(actions(fieldEvents)).containsExactly("UPDATE", "CREATE");
        JsonNode update = fieldEvents.get("items").get(0);
        assertThat(update.get("actorEmail").asString()).isEqualTo(manager.getEmail());
        assertThat(update.get("actorRoles").get(0).asString()).isEqualTo("MANAGER");
        assertThat(update.get("before").get("name").asString()).isEqualTo("Cánh đồng A");
        assertThat(update.get("after").get("name").asString()).isEqualTo("Cánh đồng B");

        assertThat(actions(read(list(token, "search=manager@example&entityType=FIELD")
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
    void managersReadBusinessEventsButNeverAccountEvents() throws Exception {
        UserAccount manager = users.saveAndFlush(new UserAccount(
                "manager@example.test", "Manager", admin.getPasswordHash(), Set.of(Role.MANAGER), clock.instant()));
        String token = login(manager);
        createField(token, "Cánh đồng A").andExpect(status().isCreated());
        failedLogin(operator.getEmail(), "Wrong-Password-123");

        assertThat(actions(events(token, ""))).containsExactly("CREATE");
        assertThat(actions(events(token, "entityType=USER_ACCOUNT"))).isEmpty();
        assertThat(actions(events(token, "involving=" + operator.getId()))).isEmpty();
        assertThat(actions(events(token, "actorId=" + manager.getId()))).containsExactly("CREATE");
        assertThat(actions(events(login(admin), "entityType=USER_ACCOUNT"))).contains("LOGIN_FAILED", "LOGIN");
    }

    /** Nhóm chốt 24/12/2026: Manager xem được nhật ký pin và lượt bay, không chỉ drone. */
    @Test
    void managersReadBatteryAndFlightRecordEvents() throws Exception {
        UserAccount manager = users.saveAndFlush(new UserAccount(
                "manager@example.test", "Manager", admin.getPasswordHash(), Set.of(Role.MANAGER), clock.instant()));
        String token = login(manager);
        audit.record(admin.getId(), "BATTERY", UUID.randomUUID(), "RECORD_SOH", null, null, null);
        audit.record(admin.getId(), "BATTERY_IMPORT", UUID.randomUUID(), "IMPORT_SOH", null, null, null);
        audit.record(admin.getId(), "FLIGHT_RECORD", UUID.randomUUID(), "RECORD_PREFLIGHT_SOC", null, null, null);

        assertThat(actions(events(token, "entityType=BATTERY"))).containsExactly("RECORD_SOH");
        assertThat(actions(events(token, "entityType=BATTERY_IMPORT"))).containsExactly("IMPORT_SOH");
        assertThat(actions(events(token, "entityType=FLIGHT_RECORD"))).containsExactly("RECORD_PREFLIGHT_SOC");
    }

    @Test
    void eventsOfATicketAreFoundByTicketEvenWhenTheyHappenOnItsRecords() throws Exception {
        UUID ticket = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.tickets (id, code, title, created_by, status, created_at, updated_at, ticket_type, source)
                VALUES (?, 'T-AUDIT', 'Audit ticket', ?, 'IN_PROGRESS', now(), now(), 'MISSION_REQUEST', 'INTERNAL')
                """, ticket, admin.getId());
        try {
            audit.recordForTicket(
                    ticket, admin.getId(), "TICKET", ticket, "ASSIGN", null, Map.of("manager", "B"), "Bàn giao");
            audit.recordForTicket(
                    ticket, admin.getId(), "FLIGHT_RECORD", UUID.randomUUID(), "UPDATE", null, null, null);
            audit.record(admin.getId(), "DRONE", UUID.randomUUID(), "UPDATE", null, null, null);

            JsonNode found = events(login(admin), "ticketId=" + ticket);
            assertThat(actions(found)).containsExactlyInAnyOrder("ASSIGN", "UPDATE");
            assertThat(found.get("items").get(0).get("ticketId").asString()).isEqualTo(ticket.toString());
        } finally {
            clearAuditEvents();
            jdbc.update("DELETE FROM public.tickets WHERE id = ?", ticket);
        }
    }

    @Test
    void rolesWithoutAuditPermissionsAreRejectedAndSoAreBadFilters() throws Exception {
        mvc.perform(get("/api/v1/audit-events")).andExpect(status().isUnauthorized());
        list(login(operator), "").andExpect(status().isForbidden());
        UserAccount expert = users.saveAndFlush(new UserAccount(
                "expert@example.test", "Expert", admin.getPasswordHash(), Set.of(Role.EXPERT), clock.instant()));
        list(login(expert), "").andExpect(status().isForbidden());

        String token = login(admin);
        list(token, "size=101").andExpect(status().isBadRequest());
        list(token, "page=-1").andExpect(status().isBadRequest());
        list(token, "actorId=not-a-uuid").andExpect(status().isBadRequest());
        list(token, "from=hom-qua").andExpect(status().isBadRequest());
        list(token, "from=2026-12-12T00:00:00Z&to=2026-12-01T00:00:00Z").andExpect(status().isBadRequest());
    }

    @Test
    void theRoleAtTheTimeIsKeptAfterTheRoleChangesAndCanBeFiltered() throws Exception {
        UserAccount person = users.saveAndFlush(new UserAccount(
                "person@example.test", "Person", admin.getPasswordHash(), Set.of(Role.MANAGER), clock.instant()));
        createField(login(person), "Cánh đồng A").andExpect(status().isCreated());
        String token = login(admin);
        send(put("/api/v1/users/" + person.getId() + "/roles"), token, Map.of("roles", List.of("TECHNICIAN")))
                .andExpect(status().isOk());

        JsonNode asManager = events(token, "actorRole=MANAGER");
        assertThat(actions(asManager)).containsExactly("CREATE", "LOGIN");
        assertThat(asManager.get("items").get(0).get("actorRole").asString()).isEqualTo("MANAGER");
        assertThat(asManager.get("items").get(0).get("actorRoles").get(0).asString())
                .isEqualTo("TECHNICIAN");
        assertThat(actions(events(token, "actorRole=TECHNICIAN"))).isEmpty();
        list(token, "actorRole=GUEST").andExpect(status().isBadRequest());
    }

    @Test
    void deniedRequestsAreLoggedForAdminsOnly() throws Exception {
        String operatorToken = login(operator);
        send(
                        post("/api/v1/fields"),
                        operatorToken,
                        Map.of(
                                "customerId",
                                UUID.randomUUID(),
                                "reason",
                                "Denied test",
                                "field",
                                Map.of("name", "Không được phép", "declaredArea", 1)))
                .andExpect(status().isForbidden());

        JsonNode denied = events(login(admin), "actionCode=ACCESS_DENIED");
        assertThat(actions(denied)).containsExactly("ACCESS_DENIED");
        JsonNode event = denied.get("items").get(0);
        assertThat(event.get("actorEmail").asString()).isEqualTo(operator.getEmail());
        assertThat(event.get("actorRole").asString()).isEqualTo("OPERATOR");
        assertThat(event.get("entityKey").asString()).isEqualTo("POST /api/v1/fields");

        UserAccount manager = users.saveAndFlush(new UserAccount(
                "manager@example.test", "Manager", admin.getPasswordHash(), Set.of(Role.MANAGER), clock.instant()));
        assertThat(actions(events(login(manager), "actionCode=ACCESS_DENIED"))).isEmpty();
    }

    @Test
    void theDatabaseRejectsChangingOrDeletingEvents() throws Exception {
        login(operator);
        assertThatThrownBy(() -> jdbc.update("UPDATE public.audit_events SET reason = 'sửa'"))
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM public.audit_events")).hasStackTraceContaining("append-only");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.audit_events", Integer.class))
                .isEqualTo(1);
    }

    private void failedLogin(String email, String password) throws Exception {
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("email", email, "password", password))))
                .andExpect(status().isUnauthorized());
    }

    private ResultActions createField(String managerToken, String name) throws Exception {
        var customer = users.saveAndFlush(new UserAccount(
                "audit-owner@example.test",
                "Customer",
                admin.getPasswordHash(),
                Set.of(Role.CUSTOMER),
                clock.instant()));
        return send(
                post("/api/v1/fields"),
                managerToken,
                Map.of(
                        "customerId",
                        customer.getId(),
                        "reason",
                        "Test field creation",
                        "field",
                        Map.of("name", name, "declaredArea", 1)));
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String token, Object payload) throws Exception {
        return mvc.perform(request.header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(payload)));
    }

    private ResultActions list(String token, String query) throws Exception {
        return mvc.perform(get("/api/v1/audit-events?" + query).header("Authorization", bearer(token)));
    }

    private JsonNode events(String token, String query) throws Exception {
        return read(list(token, query)
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    private static List<String> actions(JsonNode page) {
        List<String> result = new ArrayList<>();
        page.get("items").forEach(item -> result.add(item.get("actionCode").asString()));
        return result;
    }
}
