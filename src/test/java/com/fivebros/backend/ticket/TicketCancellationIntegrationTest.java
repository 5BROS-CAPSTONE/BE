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
    void managersPickAnotherActiveManagerOrExpertWithoutSeeingAccountDetails() throws Exception {
        UserAccount colleague = user("colleague", Role.MANAGER);
        UserAccount expert = user("expert", Role.EXPERT);
        UserAccount locked = user("locked", Role.MANAGER);
        db.update("UPDATE public.user_accounts SET status = 'DISABLED' WHERE id = ?", locked.getId());
        String path = "/api/v1/tickets/assignees";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", bearer(customerToken))).andExpect(status().isForbidden());
        mvc.perform(get(path).header("Authorization", bearer(login(operator)))).andExpect(status().isForbidden());
        JsonNode people = parse(mvc.perform(get(path).header("Authorization", bearer(managerToken)))
                .andExpect(status().isOk()));
        assertThat(people).hasSize(2);
        assertThat(people.get(0).propertyNames()).containsExactlyInAnyOrder("id", "name", "role");
        assertThat(people.get(0).get("id").asString())
                .isEqualTo(colleague.getId().toString());
        assertThat(people.get(1).get("id").asString()).isEqualTo(expert.getId().toString());
        assertThat(people.get(1).get("role").asString()).isEqualTo("EXPERT");

        JsonNode accepted = accepted();
        for (UserAccount wrong : List.of(locked, operator, manager)) {
            action(managerToken, accepted, "ASSIGN", Map.of("recipientId", wrong.getId()))
                    .andExpect(status().isBadRequest());
        }
        action(managerToken, accepted, "ASSIGN", Map.of()).andExpect(status().isBadRequest());
    }

    @Test
    void expertSeesOnlyHandedTicketsAndReturnsThemWithAnInternalOpinion() throws Exception {
        UserAccount expert = user("expert", Role.EXPERT);
        String expertToken = login(expert);
        JsonNode accepted = accepted();
        mvc.perform(get(path(accepted)).header("Authorization", bearer(expertToken)))
                .andExpect(status().isNotFound());
        action(expertToken, accepted, "RETURN_TO_MANAGER", Map.of("content", "Fine"))
                .andExpect(status().isNotFound());
        assertThat(count(expertToken, "")).isZero();

        JsonNode handed = act(managerToken, accepted, "ASSIGN", Map.of("recipientId", expert.getId()));
        assertThat(handed.get("assignedManagerId").asString())
                .isEqualTo(manager.getId().toString());
        assertThat(notified(expert.getId())).containsExactly("ASSIGN");
        mvc.perform(get("/api/v1/internal-notifications").header("Authorization", bearer(expertToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));
        assertThat(count(expertToken, "")).isEqualTo(1);
        mvc.perform(get(path(handed)).header("Authorization", bearer(expertToken)))
                .andExpect(status().isOk());

        // Expert không quyết định thay Manager.
        for (String decision : List.of("ACCEPT", "RESOLVE", "CANCEL", "ASSIGN", "RECALL", "SUBMIT")) {
            action(expertToken, handed, decision, REASON).andExpect(status().isForbidden());
        }
        mvc.perform(get(path(handed) + "/cancellation-requests").header("Authorization", bearer(expertToken)))
                .andExpect(status().isForbidden());
        action(managerToken, handed, "RETURN_TO_MANAGER", Map.of("content", "Fine"))
                .andExpect(status().isForbidden());
        action(expertToken, handed, "RETURN_TO_MANAGER", Map.of("content", " ")).andExpect(status().isBadRequest());

        // Khách xin hủy lúc phiếu ở Expert: Manager đã tiếp nhận quyết định, Expert vẫn trả phiếu được.
        JsonNode waiting =
                parse(requestCancellation(customerToken, handed, REASON).andExpect(status().isCreated()));
        assertThat(notified(manager.getId())).contains("CANCELLATION_REQUESTED");
        JsonNode returned = act(expertToken, waiting, "RETURN_TO_MANAGER", Map.of("content", "Wind is too strong"));
        assertThat(returned.get("status").asString()).isEqualTo("IN_PROGRESS");
        assertThat(returned.get("currentAssigneeId").asString())
                .isEqualTo(manager.getId().toString());
        assertThat(notified(manager.getId())).contains("RETURN_TO_MANAGER");
        assertThat(count(expertToken, "")).isEqualTo(1);
        assertThat(count(expertToken, "?assignedToMe=true")).isZero();
        action(expertToken, returned, "RETURN_TO_MANAGER", Map.of("content", "Again"))
                .andExpect(status().isForbidden());

        send(post(path(returned) + "/comments"), expertToken, Map.of("content", "Check again tomorrow"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.internal").value(true));
        send(post(path(returned) + "/comments"), managerToken, Map.of("content", "Staff only", "internal", true))
                .andExpect(status().isCreated());
        send(post(path(returned) + "/comments"), customerToken, Map.of("content", "Hello", "internal", true))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.internal").value(false));
        assertThat(comments(managerToken, returned)).hasSize(4);
        assertThat(comments(expertToken, returned)).hasSize(4);
        assertThat(comments(customerToken, returned)).hasSize(1);
        mvc.perform(get(path(returned) + "/history").header("Authorization", bearer(customerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.type in ['ASSIGN', 'RETURN_TO_MANAGER'])]")
                        .isEmpty());
    }

    @Test
    void acceptingManagerTakesTheTicketBackFromAnyoneInTheChain() throws Exception {
        UserAccount second = user("second", Role.MANAGER);
        UserAccount expert = user("expert", Role.EXPERT);
        String secondToken = login(second);
        JsonNode review = act(managerToken, submitted(), "START_REVIEW", Map.of());
        action(managerToken, review, "RECALL", REASON).andExpect(status().isConflict());

        JsonNode accepted = act(managerToken, review, "ACCEPT", Map.of());
        action(managerToken, accepted, "RECALL", REASON).andExpect(status().isConflict());
        JsonNode handed = act(managerToken, accepted, "ASSIGN", Map.of("recipientId", second.getId()));
        handed = act(secondToken, handed, "ASSIGN", Map.of("recipientId", expert.getId()));
        UUID planned = flight(UUID.fromString(handed.get("id").asString()), 1, "PLANNED");
        JsonNode waiting =
                parse(requestCancellation(customerToken, handed, REASON).andExpect(status().isCreated()));

        action(managerToken, waiting, "RECALL", Map.of()).andExpect(status().isBadRequest());
        action(secondToken, waiting, "RECALL", REASON)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TICKET_NOT_RESPONSIBLE"));
        action(customerToken, waiting, "RECALL", REASON).andExpect(status().isForbidden());
        action(managerToken, handed, "RECALL", REASON)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        JsonNode recalled = act(managerToken, waiting, "RECALL", REASON);
        assertThat(recalled.get("status").asString()).isEqualTo("IN_PROGRESS");
        assertThat(recalled.get("currentAssigneeId").asString())
                .isEqualTo(manager.getId().toString());
        assertThat(flightStatus(planned)).isEqualTo("PLANNED");
        assertThat(notified(expert.getId())).containsExactlyInAnyOrder("ASSIGN", "ASSIGNMENT_RECALLED");
        assertThat(notified(manager.getId())).contains("RECALL");
        mvc.perform(get(path(recalled)).header("Authorization", bearer(login(expert))))
                .andExpect(status().isOk());
        mvc.perform(get(path(recalled) + "/history").header("Authorization", bearer(customerToken)))
                .andExpect(jsonPath("$[?(@.type == 'RECALL')]").isEmpty());
        // Yêu cầu hủy vẫn còn đó và phải được quyết định trước khi làm tiếp.
        action(managerToken, recalled, "REQUEST_INFORMATION", Map.of("content", "Which gate?"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CANCELLATION_PENDING"));
        assertThat(db.queryForObject(
                        """
                SELECT count(*) FROM public.audit_events
                WHERE ticket_id = ? AND action_code = 'RECALL' AND reason IS NOT NULL
                """, Integer.class, UUID.fromString(recalled.get("id").asString())))
                .isEqualTo(1);
    }

    /** Gọi thẳng service vì lần gửi lặp không đổi dữ liệu nên cũng không ghi nhật ký. */
    @Test
    void repeatedRecallReturnsTheFirstResult() throws Exception {
        UserAccount second = user("second", Role.MANAGER);
        JsonNode handed = act(managerToken, accepted(), "ASSIGN", Map.of("recipientId", second.getId()));
        UUID id = UUID.fromString(handed.get("id").asString());
        var recall = new Command(
                version(handed),
                Action.RECALL,
                null,
                "Back to me",
                null,
                null,
                null,
                null,
                null,
                UUID.randomUUID(),
                null,
                null);
        Summary first = tickets.act(id, manager.getId(), recall);
        assertThat(tickets.act(id, manager.getId(), recall)).isEqualTo(first);
    }

    @Test
    void whoeverAcceptsBecomesResponsibleAndReceivesTheCustomersReplies() throws Exception {
        UserAccount second = user("second", Role.MANAGER);
        String secondToken = login(second);
        JsonNode review = act(managerToken, submitted(), "START_REVIEW", Map.of());
        JsonNode handed = act(managerToken, review, "ASSIGN", Map.of("recipientId", second.getId()));
        assertThat(handed.get("status").asString()).isEqualTo("UNDER_REVIEW");
        JsonNode accepted = act(secondToken, handed, "ACCEPT", Map.of());
        assertThat(accepted.get("assignedManagerId").asString())
                .isEqualTo(second.getId().toString());
        // Người chỉ bàn giao trước khi tiếp nhận không thu hồi được, nhưng vẫn thấy phiếu trong danh sách.
        action(managerToken, accepted, "RECALL", REASON).andExpect(status().isForbidden());
        assertThat(count(managerToken, "")).isEqualTo(1);
        JsonNode asked = act(secondToken, accepted, "REQUEST_INFORMATION", Map.of("content", "Which gate?"));
        JsonNode answered = act(customerToken, asked, "PROVIDE_INFORMATION", Map.of("content", "North"));
        assertThat(answered.get("currentAssigneeId").asString())
                .isEqualTo(second.getId().toString());
    }

    @Test
    void everyCustomerReplyReturnsToWhoeverSentTheTicketToTheCustomer() throws Exception {
        UserAccount second = user("second", Role.MANAGER);
        String secondToken = login(second);
        JsonNode ticket = act(managerToken, accepted(), "ASSIGN", Map.of("recipientId", second.getId()));

        ticket = act(secondToken, ticket, "REQUEST_INFORMATION", Map.of("content", "Which gate?"));
        ticket = act(customerToken, ticket, "PROVIDE_INFORMATION", Map.of("content", "North"));
        assertProcessor(ticket, second);

        Map<String, Object> proposal = Map.of("reason", "Rain", "mission", mission());
        ticket = act(secondToken, ticket, "PROPOSE_CHANGE", proposal);
        ticket = act(
                customerToken,
                ticket,
                "REQUEST_CHANGES",
                Map.of("revisionNo", 2, "content", "Later", "reason", "Busy"));
        assertProcessor(ticket, second);

        ticket = act(secondToken, ticket, "PROPOSE_CHANGE", proposal);
        ticket = act(customerToken, ticket, "ACCEPT_CHANGE", Map.of("revisionNo", 3));
        assertProcessor(ticket, second);

        Map<String, Object> result = Map.of("content", "Done", "outcome", "NOT_COMPLETED", "reason", "Rain");
        ticket = act(secondToken, ticket, "RESOLVE", result);
        ticket = act(customerToken, ticket, "REOPEN", Map.of("reason", "Try again"));
        assertProcessor(ticket, second);
        assertThat(notified(second.getId()))
                .contains("PROVIDE_INFORMATION", "REQUEST_CHANGES", "ACCEPT_CHANGE", "REOPEN");

        // Manager phụ trách thu hồi rồi tự hỏi khách thì câu trả lời về lại chính người đó.
        ticket = act(managerToken, ticket, "RECALL", REASON);
        ticket = act(managerToken, ticket, "START_REWORK", Map.of());
        ticket = act(managerToken, ticket, "REQUEST_INFORMATION", Map.of("content", "Which crop?"));
        ticket = act(customerToken, ticket, "PROVIDE_INFORMATION", Map.of("content", "Rice"));
        assertProcessor(ticket, manager);
    }

    @Test
    void aReplyBeforeAcceptanceAlsoReturnsToTheManagerWhoAsked() throws Exception {
        UserAccount second = user("second", Role.MANAGER);
        String secondToken = login(second);
        JsonNode review = act(managerToken, submitted(), "START_REVIEW", Map.of());
        JsonNode handed = act(managerToken, review, "ASSIGN", Map.of("recipientId", second.getId()));
        JsonNode asked = act(secondToken, handed, "REQUEST_INFORMATION", Map.of("content", "Which gate?"));
        JsonNode answered = act(customerToken, asked, "PROVIDE_INFORMATION", Map.of("content", "North"));
        assertThat(answered.get("status").asString()).isEqualTo("SUBMITTED");
        assertProcessor(answered, second);
        assertThat(act(secondToken, answered, "START_REVIEW", Map.of())
                        .get("status")
                        .asString())
                .isEqualTo("UNDER_REVIEW");
    }

    @Test
    void theReplyGoesToTheResponsibleManagerWhenTheOneWhoAskedIsLocked() throws Exception {
        UserAccount second = user("second", Role.MANAGER);
        JsonNode handed = act(managerToken, accepted(), "ASSIGN", Map.of("recipientId", second.getId()));
        JsonNode asked = act(login(second), handed, "REQUEST_INFORMATION", Map.of("content", "Which gate?"));
        db.update("UPDATE public.user_accounts SET status = 'DISABLED' WHERE id = ?", second.getId());
        JsonNode answered = act(customerToken, asked, "PROVIDE_INFORMATION", Map.of("content", "North"));
        assertProcessor(answered, manager);
        assertThat(notified(manager.getId())).contains("PROVIDE_INFORMATION");
    }

    /** Khách chỉ thấy Manager phụ trách, nên hỏi bằng tài khoản Manager để biết ai đang giữ phiếu. */
    private void assertProcessor(JsonNode ticket, UserAccount expected) throws Exception {
        mvc.perform(get(path(ticket)).header("Authorization", bearer(managerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket.currentAssigneeId")
                        .value(expected.getId().toString()));
    }

    private Map<String, Object> mission() {
        return Map.of(
                "fieldId",
                fieldId,
                "missionTypeId",
                missionType,
                "objective",
                "Spray the north half",
                "requestedStartAt",
                "2099-01-02T06:00:00+07:00",
                "requestedEndAt",
                "2099-01-02T11:00:00+07:00");
    }

    @Test
    void managerCancelsTheWholeTicketUnlessAFlightIsInTheAir() throws Exception {
        JsonNode accepted = accepted();
        UUID ticket = UUID.fromString(accepted.get("id").asString());
        UUID planned = flight(ticket, 1, "PLANNED");
        UUID flying = flight(ticket, 2, "IN_FLIGHT");
        action(managerToken, accepted, "CANCEL", Map.of()).andExpect(status().isBadRequest());
        action(managerToken, accepted, "CANCEL", REASON)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FLIGHT_IN_PROGRESS"));
        assertThat(flightStatus(planned)).isEqualTo("PLANNED");
        db.update("UPDATE public.flight_records SET status = 'COMPLETED' WHERE id = ?", flying);
        JsonNode cancelled = act(managerToken, accepted, "CANCEL", REASON);
        assertThat(cancelled.get("status").asString()).isEqualTo("CANCELLED");
        assertThat(flightStatus(planned)).isEqualTo("CANCELLED");
        assertThat(flightStatus(flying)).isEqualTo("COMPLETED");
        assertThat(customerEvents()).contains("CANCEL");
    }

    @Test
    void theResultWaitsUntilNoFlightIsPlannedOrInTheAir() throws Exception {
        JsonNode accepted = accepted();
        UUID flight = flight(UUID.fromString(accepted.get("id").asString()), 1, "PLANNED");
        Map<String, Object> result = Map.of("content", "Sprayed", "outcome", "COMPLETED");
        for (String unfinished : List.of("PLANNED", "IN_FLIGHT")) {
            db.update("UPDATE public.flight_records SET status = ? WHERE id = ?", unfinished, flight);
            action(managerToken, accepted, "RESOLVE", result)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("FLIGHT_NOT_FINISHED"));
        }
        db.update("UPDATE public.flight_records SET status = 'ABORTED' WHERE id = ?", flight);
        assertThat(act(managerToken, accepted, "RESOLVE", result).get("status").asString())
                .isEqualTo("RESOLVED");
    }

    @Test
    void historyKeepsEveryVersionTheCustomerSentAndNamesThePeople() throws Exception {
        JsonNode reviewed = act(managerToken, submitted(), "START_REVIEW", Map.of());
        JsonNode asked = act(managerToken, reviewed, "REQUEST_INFORMATION", Map.of("content", "Which crop?"));
        JsonNode edited = parse(send(
                        put(path(asked) + "/draft"),
                        customerToken,
                        Map.of(
                                "version",
                                version(asked),
                                "title",
                                "Spray rice",
                                "mission",
                                Map.of(
                                        "fieldId",
                                        fieldId,
                                        "missionTypeId",
                                        missionType,
                                        "objective",
                                        "Spray rice",
                                        "requestedStartAt",
                                        "2099-01-01T06:00:00+07:00",
                                        "requestedEndAt",
                                        "2099-01-01T11:00:00+07:00")))
                .andExpect(status().isOk()));
        JsonNode sent = act(customerToken, edited, "PROVIDE_INFORMATION", Map.of("content", "Rice"));
        for (String token : List.of(customerToken, managerToken)) {
            mvc.perform(get(path(sent) + "/history").header("Authorization", bearer(token)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.type == 'SUBMIT')].details.submitted.mission.objective")
                            .value("Spray crop"))
                    .andExpect(jsonPath("$[?(@.type == 'SUBMIT')].details.submitted.title")
                            .value("Spray request"))
                    .andExpect(jsonPath("$[?(@.type == 'PROVIDE_INFORMATION')].details.submitted.mission.objective")
                            .value("Spray rice"))
                    .andExpect(jsonPath("$[?(@.type == 'PROVIDE_INFORMATION')].actorName")
                            .value("Customer"))
                    .andExpect(jsonPath("$[?(@.type == 'PROVIDE_INFORMATION')].recipientName")
                            .value("manager"));
        }
        send(post(path(sent) + "/comments"), managerToken, Map.of("content", "Thanks"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.authorName").value("manager"));
        assertThat(comments(customerToken, sent).get(0).get("authorName").asString())
                .isEqualTo("manager");
    }

    @Test
    void customersSeeTheResponsibleManagerInsteadOfWhoHoldsTheTicketInside() throws Exception {
        UserAccount expert = user("expert", Role.EXPERT);
        JsonNode handed = act(managerToken, accepted(), "ASSIGN", Map.of("recipientId", expert.getId()));
        assertThat(handed.get("currentAssigneeName").asString()).isEqualTo("expert");
        JsonNode detail = parse(mvc.perform(get(path(handed)).header("Authorization", bearer(customerToken)))
                        .andExpect(status().isOk()))
                .get("ticket");
        JsonNode listed = parse(mvc.perform(get("/api/v1/tickets").header("Authorization", bearer(customerToken)))
                        .andExpect(status().isOk()))
                .get("items")
                .get(0);
        JsonNode cancelling =
                parse(requestCancellation(customerToken, handed, REASON).andExpect(status().isCreated()));
        for (JsonNode seen : List.of(detail, listed, cancelling)) {
            assertThat(seen.get("currentAssigneeId").asString())
                    .isEqualTo(manager.getId().toString());
            assertThat(seen.get("currentAssigneeName").asString()).isEqualTo("manager");
        }
    }

    private JsonNode comments(String token, JsonNode ticket) throws Exception {
        return parse(mvc.perform(get(path(ticket) + "/comments").header("Authorization", bearer(token)))
                .andExpect(status().isOk()));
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

    /** Màn hình đọc thẳng các trường này, không phải tự suy ra từ lịch sử. */
    @Test
    void ticketTellsEachScreenWhatItIsWaitingFor() throws Exception {
        UserAccount expert = user("expert", Role.EXPERT);
        JsonNode accepted = accepted();
        assertThat(accepted.get("missionTypeCode").asString()).isEqualTo("S8_CANCEL");
        assertThat(accepted.get("missionTypeName").asString()).isEqualTo("Spray");
        assertThat(accepted.get("fieldAreaM2").asInt()).isEqualTo(100);
        assertThat(accepted.get("currentAssigneeRole").asString()).isEqualTo("MANAGER");
        assertThat(accepted.get("customerTask").isNull()).isTrue();

        JsonNode asked =
                act(managerToken, accepted, "REQUEST_INFORMATION", Map.of("content", "Which gate should we use?"));
        assertThat(asked.get("customerTask").asString()).isEqualTo("INFORMATION");
        assertThat(asked.get("customerTaskReason").asString()).isEqualTo("Which gate should we use?");
        assertThat(asked.get("currentAssigneeRole").asString()).isEqualTo("CUSTOMER");
        JsonNode answered = act(customerToken, asked, "PROVIDE_INFORMATION", Map.of("content", "The north gate"));
        assertThat(answered.get("customerTask").isNull()).isTrue();

        Map<String, Object> mission = Map.of(
                "fieldId",
                fieldId,
                "missionTypeId",
                missionType,
                "objective",
                "Spray the north half",
                "requestedStartAt",
                "2099-01-02T06:00:00+07:00",
                "requestedEndAt",
                "2099-01-02T11:00:00+07:00");
        JsonNode proposed =
                act(managerToken, answered, "PROPOSE_CHANGE", Map.of("reason", "Rain forecast", "mission", mission));
        assertThat(proposed.get("customerTask").asString()).isEqualTo("CHANGE");
        assertThat(proposed.get("customerTaskReason").asString()).isEqualTo("Rain forecast");
        JsonNode agreed = act(customerToken, proposed, "ACCEPT_CHANGE", Map.of("revisionNo", 2));

        // Khách không biết phiếu đang ở Expert, kể cả qua vai trò hay giờ cập nhật.
        JsonNode handed = act(managerToken, agreed, "ASSIGN", Map.of("recipientId", expert.getId()));
        assertThat(handed.get("currentAssigneeRole").asString()).isEqualTo("EXPERT");
        mvc.perform(get(path(handed)).header("Authorization", bearer(customerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket.currentAssigneeRole").value("MANAGER"))
                .andExpect(jsonPath("$.ticket.currentAssigneeName").value("manager"))
                .andExpect(jsonPath("$.ticket.updatedAt")
                        .value(agreed.get("updatedAt").asString()));

        // Expert không đọc được danh sách cánh đồng nhưng cần thấy cánh đồng của phiếu.
        mvc.perform(get(path(handed)).header("Authorization", bearer(login(expert))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentField.name").value("Field"))
                .andExpect(jsonPath("$.currentField.areaM2").value(100))
                .andExpect(jsonPath("$.currentField.active").value(true));

        requestCancellation(customerToken, handed, REASON).andExpect(status().isCreated());
        mvc.perform(get("/api/v1/tickets").header("Authorization", bearer(managerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].cancellationReason").value("The field is flooded"));
    }

    @Test
    void staffMarksOnlyTheirOwnNotificationsAsRead() throws Exception {
        UserAccount expert = user("expert", Role.EXPERT);
        String expertToken = login(expert);
        act(managerToken, accepted(), "ASSIGN", Map.of("recipientId", expert.getId()));
        UUID notification = db.queryForObject(
                "SELECT id FROM public.internal_notifications WHERE recipient_id = ?", UUID.class, expert.getId());
        String path = "/api/v1/internal-notifications/" + notification + "/read";

        mvc.perform(post(path)).andExpect(status().isUnauthorized());
        mvc.perform(post(path).header("Authorization", bearer(customerToken))).andExpect(status().isForbidden());
        mvc.perform(post(path).header("Authorization", bearer(managerToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"));
        mvc.perform(post(path).header("Authorization", bearer(expertToken))).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/internal-notifications").header("Authorization", bearer(expertToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].readAt").isNotEmpty());
        assertThat(db.queryForObject(
                        "SELECT actor_role FROM public.audit_events WHERE entity_type = 'NOTIFICATION'"
                                + " AND action_code = 'MARK_READ'",
                        String.class))
                .isEqualTo("EXPERT");
    }

    private static Command submit(long version, UUID requestId) {
        return new Command(version, Action.SUBMIT, null, null, null, null, null, null, null, requestId, null, null);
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
