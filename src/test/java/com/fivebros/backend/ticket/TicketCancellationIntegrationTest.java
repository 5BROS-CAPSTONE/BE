package com.fivebros.backend.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.common.error.HiddenResourceException;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;
import com.fivebros.backend.ticket.dto.TicketDtos.*;

/** S8-Huy, thông báo cho khách (BS-07) và bộ lọc danh sách phiếu (REQ-05). */
class TicketCancellationIntegrationTest extends ApiIntegrationTest {
    private static final Map<String, Object> REASON = Map.of("reason", "The field is flooded");

    @Autowired
    JdbcTemplate db;

    @Autowired
    TicketService tickets;

    private UserAccount customer;
    private UserAccount manager;
    private String customerToken;
    private String managerToken;
    private UUID fieldId;
    private UUID missionType;

    @BeforeEach
    void prepare() throws Exception {
        customer = user("customer", Role.CUSTOMER);
        manager = user("manager", Role.MANAGER);
        customerToken = login(customer);
        managerToken = login(manager);
        fieldId = UUID.randomUUID();
        missionType = UUID.randomUUID();
        db.update("""
                INSERT INTO public.customer_profiles (user_id, display_name, created_at) VALUES (?, 'Customer', now())
                ON CONFLICT DO NOTHING
                """, customer.getId());
        db.update("""
                INSERT INTO public.fields
                    (id, customer_id, name, boundary_source, declared_area_m2, area_source,
                     created_by, updated_by, created_at, updated_at, verified_at)
                VALUES (?, ?, 'Field', 'NONE', 100, 'MANUAL', ?, ?, now(), now(), now())
                """, fieldId, customer.getId(), manager.getId(), manager.getId());
        db.update("""
                INSERT INTO public.mission_types
                    (id, code, name, required_field_schema, operating_parameters, is_active)
                VALUES (?, 'S8_CANCEL', 'Spray', '{}', '{}', true)
                """, missionType);
    }

    @AfterEach
    void cleanUp() {
        clearAuditEvents();
        for (String table : List.of(
                "ticket_cancellation_requests",
                "customer_notifications",
                "internal_notifications",
                "ticket_events",
                "ticket_messages",
                "flight_records",
                "ticket_requirement_revisions")) {
            db.update(
                    "DELETE FROM public." + table + " WHERE ticket_id IN (SELECT id FROM public.tickets"
                            + " WHERE customer_id = ?)",
                    customer.getId());
        }
        db.update("DELETE FROM public.tickets WHERE customer_id = ?", customer.getId());
        db.update("DELETE FROM public.fields WHERE id = ?", fieldId);
        db.update("DELETE FROM public.mission_types WHERE id = ?", missionType);
        db.update("DELETE FROM public.customer_profiles WHERE user_id = ?", customer.getId());
    }

    @Test
    void customerCancelsDirectlyOnlyBeforeAcceptance() throws Exception {
        JsonNode review = act(managerToken, submitted(), "START_REVIEW", Map.of());
        action(customerToken, review, "CANCEL", Map.of()).andExpect(status().isBadRequest());
        requestCancellation(customerToken, review, REASON).andExpect(status().isConflict());
        JsonNode cancelled = act(customerToken, review, "CANCEL", REASON);
        assertThat(cancelled.get("status").asString()).isEqualTo("CANCELLED");
        assertThat(cancelled.get("resolutionReason").asString()).isEqualTo("The field is flooded");
        assertThat(cancelled.get("currentAssigneeId").isNull()).isTrue();
        assertThat(notified(manager.getId())).contains("CUSTOMER_CANCELLED");
        assertThat(customerEvents()).doesNotContain("CANCEL");
        action(customerToken, cancelled, "CANCEL", REASON).andExpect(status().isConflict());

        JsonNode accepted = accepted();
        action(customerToken, accepted, "CANCEL", REASON)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TICKET_STATE_CONFLICT"));
    }

    @Test
    void aDraftCancelledBeforeSendingStaysPrivate() throws Exception {
        JsonNode cancelled = act(customerToken, draft(), "CANCEL", REASON);
        mvc.perform(get(path(cancelled)).header("Authorization", bearer(managerToken)))
                .andExpect(status().isNotFound());
        mvc.perform(get(path(cancelled)).header("Authorization", bearer(customerToken)))
                .andExpect(status().isOk());
    }

    @Test
    void cancellationRequestKeepsTheTicketUntilTheManagerRefuses() throws Exception {
        JsonNode accepted = accepted();
        requestCancellation(customerToken, accepted, Map.of()).andExpect(status().isBadRequest());
        requestCancellation(managerToken, accepted, REASON).andExpect(status().isForbidden());
        requestCancellation(login(user("stranger", Role.CUSTOMER)), accepted, REASON)
                .andExpect(status().isNotFound());

        JsonNode waiting =
                parse(requestCancellation(customerToken, accepted, REASON).andExpect(status().isCreated()));
        assertThat(waiting.get("status").asString()).isEqualTo("IN_PROGRESS");
        assertThat(waiting.get("currentAssigneeId").asString())
                .isEqualTo(manager.getId().toString());
        assertThat(notified(manager.getId())).contains("CANCELLATION_REQUESTED");
        requestCancellation(customerToken, waiting, REASON)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CANCELLATION_PENDING"));
        action(managerToken, waiting, "REQUEST_INFORMATION", Map.of("content", "Which gate?"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CANCELLATION_PENDING"));

        UUID request = pending(waiting);
        decide(customerToken, waiting, request, true, null).andExpect(status().isForbidden());
        decide(login(user("colleague", Role.MANAGER)), waiting, request, true, null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TICKET_NOT_ASSIGNED"));
        decide(managerToken, waiting, request, false, null).andExpect(status().isBadRequest());
        JsonNode kept = parse(decide(managerToken, waiting, request, false, "Work is nearly done")
                .andExpect(status().isOk()));
        assertThat(kept.get("status").asString()).isEqualTo("IN_PROGRESS");
        assertThat(customerEvents()).contains("REJECT_CANCELLATION");
        decide(managerToken, kept, request, true, null).andExpect(status().isConflict());
        mvc.perform(get(path(kept) + "/cancellation-requests").header("Authorization", bearer(customerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("REJECTED"))
                .andExpect(jsonPath("$[0].decisionReason").value("Work is nearly done"));
        requestCancellation(customerToken, kept, REASON).andExpect(status().isCreated());
    }

    @Test
    void approvalWaitsForTheFlightInProgressThenCancelsWhatIsStillPlanned() throws Exception {
        JsonNode accepted = accepted();
        JsonNode asked = act(managerToken, accepted, "REQUEST_INFORMATION", Map.of("content", "Which gate?"));
        UUID ticket = UUID.fromString(asked.get("id").asString());
        UUID done = flight(ticket, 1, "COMPLETED");
        UUID flying = flight(ticket, 2, "IN_FLIGHT");
        UUID planned = flight(ticket, 3, "PLANNED");
        // Phiếu đang ở phía khách nên quyền quyết định thuộc Manager đã tiếp nhận.
        JsonNode waiting =
                parse(requestCancellation(customerToken, asked, REASON).andExpect(status().isCreated()));
        UUID request = pending(waiting);
        decide(managerToken, waiting, request, true, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FLIGHT_IN_PROGRESS"));
        assertThat(flightStatus(planned)).isEqualTo("PLANNED");

        db.update("UPDATE public.flight_records SET status = 'ABORTED' WHERE id = ?", flying);
        JsonNode cancelled =
                parse(decide(managerToken, waiting, request, true, null).andExpect(status().isOk()));
        assertThat(cancelled.get("status").asString()).isEqualTo("CANCELLED");
        assertThat(flightStatus(planned)).isEqualTo("CANCELLED");
        assertThat(flightStatus(done)).isEqualTo("COMPLETED");
        assertThat(flightStatus(flying)).isEqualTo("ABORTED");
        assertThat(db.queryForList("""
                SELECT actor_role || ' ' || entity_type || ' ' || action_code FROM public.audit_events
                WHERE ticket_id = ? AND action_code LIKE '%CANCEL%'
                """, String.class, ticket))
                .containsExactlyInAnyOrder(
                        "CUSTOMER TICKET REQUEST_CANCELLATION",
                        "MANAGER FLIGHT_RECORD CANCEL",
                        "MANAGER TICKET APPROVE_CANCELLATION");
    }

    @Test
    void customersReadOnlyTheirOwnNotifications() throws Exception {
        accepted();
        String path = "/api/v1/me/notifications";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", bearer(managerToken))).andExpect(status().isForbidden());
        JsonNode page = parse(mvc.perform(get(path).header("Authorization", bearer(customerToken)))
                .andExpect(status().isOk()));
        assertThat(page.get("items").get(0).get("eventCode").asString()).isEqualTo("ACCEPT");
        assertThat(page.get("items").get(0).get("ticketTitle").asString()).isEqualTo("Spray request");
        long total = page.get("totalElements").asLong();
        unread(customerToken, total);

        String read = path + "/" + page.get("items").get(0).get("id").asString() + "/read";
        String stranger = login(user("stranger", Role.CUSTOMER));
        unread(stranger, 0);
        mvc.perform(post(read).header("Authorization", bearer(stranger))).andExpect(status().isNotFound());
        unread(customerToken, total);
        mvc.perform(post(read).header("Authorization", bearer(customerToken))).andExpect(status().isNoContent());
        unread(customerToken, total - 1);
    }

    @Test
    void listFiltersOnlyNarrowWhatTheActorMayAlreadySee() throws Exception {
        accepted();
        submitted();
        draft();
        assertThat(count(managerToken, "")).isEqualTo(2);
        assertThat(count(managerToken, "?assignedToMe=true")).isEqualTo(1);
        assertThat(count(managerToken, "?status=SUBMITTED")).isEqualTo(1);
        assertThat(count(managerToken, "?status=DRAFT")).isZero();
        assertThat(count(managerToken, "?kind=FIELD_REQUEST")).isZero();
        assertThat(count(customerToken, "")).isEqualTo(3);
        assertThat(count(customerToken, "?status=DRAFT,SUBMITTED")).isEqualTo(2);
        assertThat(count(customerToken, "?search=SPRAY")).isEqualTo(3);
        assertThat(count(customerToken, "?search=%25")).isZero();
        assertThat(count(login(user("stranger", Role.CUSTOMER)), "?search=spray"))
                .isZero();
        mvc.perform(get("/api/v1/tickets?status=UNKNOWN").header("Authorization", bearer(customerToken)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void ticketsCarryTheNamesTheScreensNeed() throws Exception {
        JsonNode draft = draft();
        assertThat(draft.get("customerName").asString()).isEqualTo("Customer");
        assertThat(draft.get("fieldName").asString()).isEqualTo("Field");
        assertThat(draft.get("requestedStartAt").asString()).isEqualTo("2098-12-31T23:00:00Z");
        assertThat(draft.get("assignedManagerName").isNull()).isTrue();
        assertThat(draft.has("labels")).isFalse();

        JsonNode accepted = accepted();
        JsonNode items = parse(mvc.perform(get("/api/v1/tickets").header("Authorization", bearer(managerToken)))
                        .andExpect(status().isOk()))
                .get("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0).get("id")).isEqualTo(accepted.get("id"));
        assertThat(items.get(0).get("customerName").asString()).isEqualTo("Customer");
        assertThat(items.get(0).get("assignedManagerName").asString()).isEqualTo("manager");
        assertThat(items.get(0).get("currentAssigneeName").asString()).isEqualTo("manager");
        assertThat(items.get(0).get("fieldId").asString()).isEqualTo(fieldId.toString());
        mvc.perform(get(path(accepted)).header("Authorization", bearer(customerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket.fieldName").value("Field"));
    }

    @Test
    void managersPickAnotherActiveManagerWithoutSeeingAccountDetails() throws Exception {
        UserAccount colleague = user("colleague", Role.MANAGER);
        UserAccount locked = user("locked", Role.MANAGER);
        db.update("UPDATE public.user_accounts SET status = 'DISABLED' WHERE id = ?", locked.getId());
        String path = "/api/v1/tickets/assignable-managers";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", bearer(customerToken))).andExpect(status().isForbidden());
        mvc.perform(get(path).header("Authorization", bearer(login(operator)))).andExpect(status().isForbidden());
        JsonNode managers = parse(mvc.perform(get(path).header("Authorization", bearer(managerToken)))
                .andExpect(status().isOk()));
        assertThat(managers).hasSize(1);
        assertThat(managers.get(0).propertyNames()).containsExactlyInAnyOrder("id", "name");
        assertThat(managers.get(0).get("id").asString())
                .isEqualTo(colleague.getId().toString());
    }

    @Test
    void newTicketsGetShortCodesNumberedPerKind() {
        List<String> codes = new java.util.ArrayList<>();
        for (Kind kind : List.of(Kind.MISSION_REQUEST, Kind.MISSION_REQUEST, Kind.FIELD_REQUEST)) {
            codes.add(tickets.createDraft(customer.getId(), new CreateDraft(kind, "Short code", null))
                    .code());
        }
        assertThat(codes.get(0)).matches("NV-\\d{6}");
        assertThat(codes.get(1)).matches("NV-\\d{6}");
        assertThat(codes.get(2)).matches("CD-\\d{6}");
        assertThat(Integer.parseInt(codes.get(1).substring(3)))
                .isEqualTo(Integer.parseInt(codes.get(0).substring(3)) + 1);
    }

    /** Gọi thẳng service: lần gửi lặp không đổi dữ liệu nên cũng không ghi nhật ký. */
    @Test
    void repeatedCreateAndSubmitReturnTheFirstResult() throws Exception {
        UUID createId = UUID.randomUUID();
        var create = new CreateDraft(Kind.MISSION_REQUEST, "Spray request", createId);
        UUID first = tickets.createDraft(customer.getId(), create).id();
        assertThat(tickets.createDraft(customer.getId(), create).id()).isEqualTo(first);
        assertThat(count(customerToken, "")).isEqualTo(1);
        UUID stranger = user("stranger", Role.CUSTOMER).getId();
        assertThatThrownBy(() -> tickets.createDraft(stranger, create))
                .isInstanceOfSatisfying(
                        ApiException.class, error -> assertThat(error.code()).isEqualTo("REQUEST_ID_USED"));

        JsonNode draft = draft();
        UUID id = UUID.fromString(draft.get("id").asString());
        var submit = submit(version(draft), UUID.randomUUID());
        Summary sent = tickets.act(id, customer.getId(), submit);
        assertThat(tickets.act(id, customer.getId(), submit)).isEqualTo(sent);
        assertThat(db.queryForObject(
                        "SELECT count(*) FROM public.ticket_events WHERE ticket_id = ? AND event_type = 'SUBMIT'",
                        Integer.class,
                        id))
                .isEqualTo(1);
        assertThatThrownBy(() -> tickets.act(id, stranger, submit)).isInstanceOf(HiddenResourceException.class);
        assertThatThrownBy(() -> tickets.act(id, customer.getId(), submit(version(draft), UUID.randomUUID())))
                .isInstanceOfSatisfying(
                        ApiException.class, error -> assertThat(error.code()).isEqualTo("VERSION_CONFLICT"));
    }

    private static Command submit(long version, UUID requestId) {
        return new Command(version, Action.SUBMIT, null, null, null, null, null, null, null, requestId);
    }

    private long count(String token, String query) throws Exception {
        return parse(mvc.perform(get(java.net.URI.create("/api/v1/tickets" + query))
                                .header("Authorization", bearer(token)))
                        .andExpect(status().isOk()))
                .get("totalElements")
                .asLong();
    }

    private void unread(String token, long expected) throws Exception {
        mvc.perform(get("/api/v1/me/notifications/unread-count").header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unread").value(expected));
    }

    private UserAccount user(String name, Role role) {
        return users.saveAndFlush(new UserAccount(
                name + "@s8-cancel.test", name, admin.getPasswordHash(), Set.of(role), clock.instant()));
    }

    private JsonNode draft() throws Exception {
        JsonNode created = parse(send(
                        post("/api/v1/tickets"),
                        customerToken,
                        Map.of("kind", "MISSION_REQUEST", "title", "Spray request"))
                .andExpect(status().isCreated()));
        return parse(send(
                        put(path(created) + "/draft"),
                        customerToken,
                        Map.of(
                                "version",
                                version(created),
                                "title",
                                "Spray request",
                                "mission",
                                Map.of(
                                        "fieldId",
                                        fieldId,
                                        "missionTypeId",
                                        missionType,
                                        "objective",
                                        "Spray crop",
                                        "requestedStartAt",
                                        "2099-01-01T06:00:00+07:00",
                                        "requestedEndAt",
                                        "2099-01-01T11:00:00+07:00")))
                .andExpect(status().isOk()));
    }

    private JsonNode submitted() throws Exception {
        return act(customerToken, draft(), "SUBMIT", Map.of());
    }

    private JsonNode accepted() throws Exception {
        return act(managerToken, act(managerToken, submitted(), "START_REVIEW", Map.of()), "ACCEPT", Map.of());
    }

    private JsonNode act(String token, JsonNode ticket, String action, Map<String, Object> extra) throws Exception {
        return parse(action(token, ticket, action, extra).andExpect(status().isOk()));
    }

    private ResultActions action(String token, JsonNode ticket, String action, Map<String, Object> extra)
            throws Exception {
        Map<String, Object> request = new HashMap<>(extra);
        request.put("action", action);
        request.put("version", version(ticket));
        return send(post(path(ticket) + "/actions"), token, request);
    }

    private ResultActions requestCancellation(String token, JsonNode ticket, Map<String, Object> extra)
            throws Exception {
        Map<String, Object> request = new HashMap<>(extra);
        request.put("version", version(ticket));
        return send(post(path(ticket) + "/cancellation-requests"), token, request);
    }

    private ResultActions decide(String token, JsonNode ticket, UUID request, boolean approve, String reason)
            throws Exception {
        Map<String, Object> decision = new HashMap<>(Map.of("version", version(ticket), "approve", approve));
        if (reason != null) decision.put("reason", reason);
        return send(post(path(ticket) + "/cancellation-requests/" + request + "/decision"), token, decision);
    }

    private UUID pending(JsonNode ticket) throws Exception {
        return UUID.fromString(parse(mvc.perform(get(path(ticket) + "/cancellation-requests")
                                .header("Authorization", bearer(managerToken)))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$[0].status").value("PENDING")))
                .get(0)
                .get("id")
                .asString());
    }

    private UUID flight(UUID ticket, int attempt, String status) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO public.flight_records (id, ticket_id, attempt_no, status, created_at, created_by)
                VALUES (?, ?, ?, ?, now(), ?)
                """, id, ticket, attempt, status, manager.getId());
        return id;
    }

    private String flightStatus(UUID id) {
        return db.queryForObject("SELECT status FROM public.flight_records WHERE id = ?", String.class, id);
    }

    private List<String> notified(UUID recipient) {
        return db.queryForList(
                "SELECT event_code FROM public.internal_notifications WHERE recipient_id = ?", String.class, recipient);
    }

    private List<String> customerEvents() {
        return db.queryForList(
                "SELECT event_code FROM public.customer_notifications WHERE recipient_id = ?",
                String.class,
                customer.getId());
    }

    private ResultActions send(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
            String token,
            Object content)
            throws Exception {
        return mvc.perform(request.header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(content)));
    }

    private JsonNode parse(ResultActions response) throws Exception {
        return read(response.andReturn().getResponse().getContentAsString());
    }

    private static long version(JsonNode ticket) {
        return ticket.get("version").asLong();
    }

    private static String path(JsonNode ticket) {
        return "/api/v1/tickets/" + ticket.get("id").asString();
    }
}
