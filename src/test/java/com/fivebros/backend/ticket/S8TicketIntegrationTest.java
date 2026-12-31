package com.fivebros.backend.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class S8TicketIntegrationTest extends ApiIntegrationTest {
    @TempDir
    static Path storage;

    @Autowired
    JdbcTemplate db;

    private UUID ticketId;
    private UUID customerId;
    private UUID fieldId;
    private UUID missionType;
    private String customerToken;
    private String managerToken;
    private UUID managerId;

    @DynamicPropertySource
    static void attachmentStorage(DynamicPropertyRegistry properties) {
        properties.add("S8_ATTACHMENT_DIRECTORY", () -> storage.toAbsolutePath().toString());
    }

    @AfterEach
    void cleanUp() {
        if (ticketId != null) {
            clearAuditEvents();
            db.update("""
                    DELETE FROM public.ticket_attachments WHERE message_id IN
                    (SELECT id FROM public.ticket_messages WHERE ticket_id = ?)
                    """, ticketId);
            for (String table : new String[] {
                "ticket_messages",
                "ticket_events",
                "internal_notifications",
                "customer_notifications",
                "field_requests",
                "ticket_requirement_revisions"
            }) {
                db.update("DELETE FROM public." + table + " WHERE ticket_id = ?", ticketId);
            }
            db.update("DELETE FROM public.tickets WHERE id = ?", ticketId);
        }
        if (missionType != null) db.update("DELETE FROM public.mission_types WHERE id = ?", missionType);
        if (fieldId != null) db.update("DELETE FROM public.fields WHERE id = ?", fieldId);
        if (customerId != null) db.update("DELETE FROM public.customer_profiles WHERE user_id = ?", customerId);
    }

    @Test
    void customerCanReopenAndCloseTheSameTicketWithTwoSeparateResults() throws Exception {
        JsonNode draft = setup("MISSION_REQUEST");
        long v = version(draft);
        action(customerToken, v, "SUBMIT", Map.of()).andExpect(status().isBadRequest());
        prepareField();
        missionType = UUID.randomUUID();
        db.update("""
                INSERT INTO public.mission_types
                    (id, code, name, required_field_schema, operating_parameters, is_active)
                VALUES (?, 'S8_SPRAY', 'Spray',
                    '{"required":["dose"],"properties":{"dose":{"type":"number","minimum":1}}}', '{}', true)
                """, missionType);
        v = version(saved(saveMission(v, Map.of())));
        action(customerToken, v, "SUBMIT", Map.of()).andExpect(status().isBadRequest());
        v = version(saved(saveMission(v, Map.of("dose", 2))));
        JsonNode submitted = done(customerToken, v, "SUBMIT", "SUBMITTED", Map.of());
        assertThat(submitted.get("code").asString()).isEqualTo(draft.get("code").asString());
        JsonNode underReview = done(managerToken, version(submitted), "START_REVIEW", "UNDER_REVIEW", Map.of());
        JsonNode needsInfo = done(
                managerToken,
                version(underReview),
                "REQUEST_INFORMATION",
                "NEEDS_INFO",
                Map.of("content", "Confirm the field details"));
        JsonNode supplemented = done(
                customerToken,
                version(needsInfo),
                "PROVIDE_INFORMATION",
                "SUBMITTED",
                Map.of("content", "Field details confirmed"));
        v = version(done(managerToken, version(supplemented), "START_REVIEW", "UNDER_REVIEW", Map.of()));
        JsonNode accepted = done(managerToken, v, "ACCEPT", "IN_PROGRESS", Map.of());
        JsonNode proposal = done(
                managerToken,
                version(accepted),
                "PROPOSE_CHANGE",
                "NEEDS_INFO",
                Map.of("reason", "Changed dose", "mission", mission(Map.of("dose", 3))));
        action(customerToken, version(proposal), "ACCEPT_CHANGE", Map.of("revisionNo", 1))
                .andExpect(status().isConflict());
        JsonNode approved =
                done(customerToken, version(proposal), "ACCEPT_CHANGE", "IN_PROGRESS", Map.of("revisionNo", 2));
        mvc.perform(get(path()).header("Authorization", bearer(customerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revisions[0].status").value("SUPERSEDED"))
                .andExpect(jsonPath("$.revisions[1].status").value("APPLIED"));
        JsonNode first = done(
                managerToken,
                version(approved),
                "RESOLVE",
                "RESOLVED",
                Map.of("outcome", "PARTIALLY_COMPLETED", "content", "First result", "reason", "Stopped early"));
        action(managerToken, version(first), "CLOSE", Map.of()).andExpect(status().isForbidden());
        JsonNode reopened = done(customerToken, version(first), "REOPEN", "RE_OPEN", Map.of("reason", "Please resume"));
        assertThat(reopened.get("currentAssigneeId").asString()).isEqualTo(managerId.toString());
        mvc.perform(get(path()).header("Authorization", bearer(managerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket.status").value("RE_OPEN"));
        JsonNode resumed = done(managerToken, version(reopened), "START_REWORK", "IN_PROGRESS", Map.of());
        assertThat(resumed.get("acceptedAt")).isEqualTo(accepted.get("acceptedAt"));
        JsonNode second = done(
                managerToken,
                version(resumed),
                "RESOLVE",
                "RESOLVED",
                Map.of("outcome", "COMPLETED", "content", "Final result"));
        JsonNode closed = done(customerToken, version(second), "CLOSE", "CLOSED", Map.of());
        assertThat(closed.get("closedBy").asString()).isEqualTo(customerId.toString());
        assertThat(closed.get("currentAssigneeId").asString()).isEqualTo(managerId.toString());
        mvc.perform(get(path() + "/history").header("Authorization", bearer(customerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath(
                        "$[?(@.type == 'RESOLVE')].details.content",
                        org.hamcrest.Matchers.contains("First result", "Final result")));
        assertThat(audited())
                .containsExactly(
                        "CUSTOMER CREATE",
                        "CUSTOMER UPDATE",
                        "CUSTOMER UPDATE",
                        "CUSTOMER SUBMIT",
                        "MANAGER START_REVIEW",
                        "MANAGER REQUEST_INFORMATION",
                        "CUSTOMER PROVIDE_INFORMATION",
                        "MANAGER START_REVIEW",
                        "MANAGER ACCEPT",
                        "MANAGER PROPOSE_CHANGE",
                        "CUSTOMER ACCEPT_CHANGE",
                        "MANAGER RESOLVE",
                        "CUSTOMER REOPEN",
                        "MANAGER START_REWORK",
                        "MANAGER RESOLVE",
                        "CUSTOMER CLOSE");
    }

    @Test
    void fieldAreaUpdateRequiresEvidenceBeforeSubmittingAndCommentsDoNotChangeState() throws Exception {
        JsonNode draft = setup("FIELD_REQUEST");
        prepareField();
        long v = version(saved(saveField(version(draft))));
        action(customerToken, v, "SUBMIT", Map.of()).andExpect(status().isBadRequest());
        upload(v, "not a PDF").andExpect(status().isBadRequest());
        JsonNode upload = parse(upload(v, "%PDF-1.7\nExample\n%%EOF").andExpect(status().isCreated()));
        String documentId = upload.get("id").asString();
        mvc.perform(get(path() + "/attachments/" + documentId).header("Authorization", bearer(customerToken)))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF));
        assertThat(db.queryForObject(
                        "SELECT count(*) FROM public.audit_events WHERE action_code = 'DOWNLOAD_DOCUMENT'"
                                + " AND actor_role = 'CUSTOMER' AND after_data->>'attachmentId' = ?",
                        Integer.class,
                        documentId))
                .isEqualTo(1);
        mvc.perform(post(path() + "/attachments/" + documentId + "/remove")
                        .param("version", Long.toString(v))
                        .header("Authorization", bearer(customerToken)))
                .andExpect(status().isNoContent());
        action(customerToken, v, "SUBMIT", Map.of()).andExpect(status().isBadRequest());
        String big = "%PDF-1.7\n" + "x".repeat(1_100_000);
        try {
            // Admin đặt giới hạn tài liệu 1 MB (CFG-04).
            db.update("UPDATE public.system_settings SET pdf_max_mb = 1");
            upload(v, big)
                    .andExpect(status().is(413))
                    .andExpect(jsonPath("$.code").value("PDF_TOO_LARGE"));
            db.update("UPDATE public.system_settings SET pdf_max_mb = 2");
            upload(v, big).andExpect(status().isCreated());
            // Hạ giới hạn sau khi đã tải lên thì tài liệu cũ vẫn dùng được.
            db.update("UPDATE public.system_settings SET pdf_max_mb = 1");
            v = version(done(customerToken, v, "SUBMIT", "SUBMITTED", Map.of()));
        } finally {
            db.update("UPDATE public.system_settings SET pdf_max_mb = 20");
        }
        mvc.perform(post(path() + "/comments")
                        .header("Authorization", bearer(customerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("content", "Additional note"))))
                .andExpect(status().isCreated());
        mvc.perform(get(path()).header("Authorization", bearer(customerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.field.name").value("Updated field"));
        action(customerToken, v, "START_REVIEW", Map.of()).andExpect(status().isForbidden());
        v = version(done(managerToken, v, "START_REVIEW", "UNDER_REVIEW", Map.of()));
        v = version(done(managerToken, v, "ACCEPT", "IN_PROGRESS", Map.of()));
        v = version(done(
                managerToken,
                v,
                "PROPOSE_CHANGE",
                "NEEDS_INFO",
                Map.of(
                        "reason",
                        "Name clarification",
                        "field",
                        Map.of("action", "UPDATE", "targetFieldId", fieldId, "name", "Revised name"))));
        mvc.perform(get(path()).header("Authorization", bearer(customerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.field.name").value("Updated field"))
                .andExpect(jsonPath("$.revisions[1].field.name").value("Revised name"));
        v = version(done(
                customerToken,
                v,
                "REQUEST_CHANGES",
                "IN_PROGRESS",
                Map.of("revisionNo", 2, "reason", "Local name", "content", "Keep the previous name")));
        mvc.perform(get(path()).header("Authorization", bearer(customerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.field.name").value("Updated field"))
                .andExpect(jsonPath("$.revisions[0].status").value("APPLIED"))
                .andExpect(jsonPath("$.revisions[1].status").value("REJECTED"));
        done(managerToken, v, "CANCEL", "CANCELLED", Map.of("reason", "Customer withdrew before field work"));
        assertThat(audited()).contains("CUSTOMER UPLOAD_DOCUMENT", "CUSTOMER REMOVE_DOCUMENT", "CUSTOMER COMMENT");
        assertThat(audited()).last().isEqualTo("MANAGER CANCEL");
    }

    private java.util.List<String> audited() {
        return db.queryForList("""
                SELECT actor_role || ' ' || action_code FROM public.audit_events
                WHERE ticket_id = ? AND entity_type = 'TICKET' ORDER BY occurred_at
                """, String.class, ticketId);
    }

    @Test
    void draftAccessIsRestrictedToItsOwner() throws Exception {
        mvc.perform(get("/api/v1/tickets")).andExpect(status().isUnauthorized());
        JsonNode draft = setup("MISSION_REQUEST");
        mvc.perform(get(path()).header("Authorization", bearer(managerToken))).andExpect(status().isNotFound());
        UserAccount other = user("other@s8.test", Role.CUSTOMER);
        action(login(other), version(draft), "SUBMIT", Map.of())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TICKET_NOT_FOUND"));
        // Trả 404 để không lộ phiếu, nhưng nhật ký vẫn phải giữ lần truy cập bị từ chối.
        assertThat(db.queryForList("""
                SELECT actor_role || ' ' || reason FROM public.audit_events
                WHERE action_code = 'ACCESS_DENIED' ORDER BY occurred_at
                """, String.class))
                .containsExactly("MANAGER TICKET_ACCESS_DENIED", "CUSTOMER TICKET_ACCESS_DENIED");
        mvc.perform(get(path()).header("Authorization", bearer(login(operator))))
                .andExpect(status().isForbidden());
    }

    @Test
    void handedOverTicketIsProcessedByTheNewManagerWhoAlsoReceivesTheCustomersReply() throws Exception {
        JsonNode draft = setup("FIELD_REQUEST");
        prepareField();
        long v = version(saved(saveField(version(draft))));
        upload(v, "%PDF-1.7\nExample\n%%EOF").andExpect(status().isCreated());
        v = version(done(customerToken, v, "SUBMIT", "SUBMITTED", Map.of()));
        v = version(done(managerToken, v, "START_REVIEW", "UNDER_REVIEW", Map.of()));
        v = version(done(managerToken, v, "ACCEPT", "IN_PROGRESS", Map.of()));

        UserAccount colleague = user("colleague@s8.test", Role.MANAGER);
        String colleagueToken = login(colleague);
        Map<String, Object> question = Map.of("content", "Which gate should we use?");
        mvc.perform(get(path()).header("Authorization", bearer(colleagueToken))).andExpect(status().isOk());
        action(colleagueToken, v, "REQUEST_INFORMATION", question)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TICKET_NOT_ASSIGNED"));

        JsonNode handedOver = done(
                managerToken,
                v,
                "ASSIGN",
                "IN_PROGRESS",
                Map.of("recipientId", colleague.getId(), "content", "Khách khó tính"));
        v = version(handedOver);
        assertThat(handedOver.get("assignedManagerId").asString()).isEqualTo(managerId.toString());
        assertThat(notified(colleague.getId())).containsExactly("ASSIGN");
        assertThat(audited()).last().isEqualTo("MANAGER ASSIGN");

        // Khách không thấy việc giao phiếu và ghi chú bàn giao giữa nhân viên.
        mvc.perform(get(path() + "/history").header("Authorization", bearer(managerToken)))
                .andExpect(jsonPath("$[?(@.type == 'ASSIGN')].details.content").value("Khách khó tính"));
        mvc.perform(get(path() + "/history").header("Authorization", bearer(customerToken)))
                .andExpect(jsonPath("$[?(@.type == 'ACCEPT')]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.type == 'ASSIGN')]").isEmpty());

        action(managerToken, v, "REQUEST_INFORMATION", question).andExpect(status().isForbidden());
        mvc.perform(get(path()).header("Authorization", bearer(managerToken))).andExpect(status().isOk());
        v = version(done(colleagueToken, v, "REQUEST_INFORMATION", "NEEDS_INFO", question));
        JsonNode answered =
                done(customerToken, v, "PROVIDE_INFORMATION", "IN_PROGRESS", Map.of("content", "The north gate"));
        // Khách vẫn chỉ thấy Manager phụ trách; phía nhân viên thì phiếu về người vừa hỏi khách.
        assertThat(answered.get("currentAssigneeId").asString()).isEqualTo(managerId.toString());
        mvc.perform(get(path()).header("Authorization", bearer(managerToken)))
                .andExpect(jsonPath("$.ticket.currentAssigneeId")
                        .value(colleague.getId().toString()))
                .andExpect(jsonPath("$.ticket.assignedManagerId").value(managerId.toString()));
        assertThat(notified(colleague.getId())).containsExactlyInAnyOrder("ASSIGN", "PROVIDE_INFORMATION");
        assertThat(notified(managerId)).isEmpty();
    }

    @Test
    void staffSeeTheHistoryOnlyFromTheMomentTheCustomerSendsTheTicket() throws Exception {
        JsonNode draft = setup("FIELD_REQUEST");
        prepareField();
        long v = version(saved(saveField(version(draft))));
        upload(v, "%PDF-1.7\nExample\n%%EOF").andExpect(status().isCreated());
        v = version(done(customerToken, v, "SUBMIT", "SUBMITTED", Map.of()));
        v = version(done(managerToken, v, "START_REVIEW", "UNDER_REVIEW", Map.of()));
        v = version(done(managerToken, v, "REQUEST_INFORMATION", "NEEDS_INFO", Map.of("content", "Send the deed")));
        upload(v, "%PDF-1.7\nSecond\n%%EOF").andExpect(status().isCreated());

        var sent = java.util.List.of("SUBMIT", "START_REVIEW", "REQUEST_INFORMATION", "FIELD_DOCUMENT_UPLOADED");
        var all = java.util.List.of(
                "DRAFT_CREATED",
                "FIELD_DOCUMENT_UPLOADED",
                "SUBMIT",
                "START_REVIEW",
                "REQUEST_INFORMATION",
                "FIELD_DOCUMENT_UPLOADED");
        assertThat(history(managerToken)).isEqualTo(sent);
        assertThat(history(customerToken)).isEqualTo(all);

        v = version(done(customerToken, v, "PROVIDE_INFORMATION", "SUBMITTED", Map.of("content", "Sent")));
        v = version(done(managerToken, v, "START_REVIEW", "UNDER_REVIEW", Map.of()));
        v = version(done(managerToken, v, "ACCEPT", "IN_PROGRESS", Map.of()));
        UserAccount expert = user("expert@s8.test", Role.EXPERT);
        done(managerToken, v, "ASSIGN", "IN_PROGRESS", Map.of("recipientId", expert.getId(), "content", "Check it"));
        assertThat(history(login(expert)))
                .startsWith("SUBMIT", "START_REVIEW")
                .endsWith("ASSIGN")
                .doesNotContain("DRAFT_CREATED");

        // Phiếu Manager lập thay khách: nháp là của nhân viên nên vẫn thấy.
        db.update("UPDATE public.tickets SET created_by = ? WHERE id = ?", managerId, ticketId);
        assertThat(history(managerToken)).startsWith("DRAFT_CREATED", "FIELD_DOCUMENT_UPLOADED", "SUBMIT");
    }

    @Test
    void ticketSentWithoutSavingADraftShowsNoDraftInItsHistory() throws Exception {
        JsonNode draft = setup("FIELD_REQUEST");
        prepareField();
        long v = version(saved(saveField(version(draft))));
        upload(v, "%PDF-1.7\nExample\n%%EOF").andExpect(status().isCreated());
        assertThat(history(customerToken)).containsExactly("DRAFT_CREATED", "FIELD_DOCUMENT_UPLOADED");

        // Gửi thẳng: mã lúc tạo (cũng là id phiếu) được dùng lại lúc gửi.
        done(customerToken, v, "SUBMIT", "SUBMITTED", Map.of("requestId", ticketId));
        assertThat(history(customerToken)).containsExactly("FIELD_DOCUMENT_UPLOADED", "SUBMIT");
        assertThat(history(managerToken)).containsExactly("SUBMIT");

        // Đã lưu nháp rồi mới gửi: mã lúc gửi là mã khác nên vẫn thấy bản nháp.
        db.update("UPDATE public.tickets SET submit_request_id = ? WHERE id = ?", UUID.randomUUID(), ticketId);
        assertThat(history(customerToken)).containsExactly("DRAFT_CREATED", "FIELD_DOCUMENT_UPLOADED", "SUBMIT");
    }

    private java.util.List<String> history(String token) throws Exception {
        JsonNode events = saved(mvc.perform(get(path() + "/history").header("Authorization", bearer(token))));
        return events.valueStream().map(event -> event.get("type").asString()).toList();
    }

    private java.util.List<String> notified(UUID manager) {
        return db.queryForList(
                "SELECT event_code FROM public.internal_notifications WHERE recipient_id = ? ORDER BY created_at",
                String.class,
                manager);
    }

    private JsonNode setup(String kind) throws Exception {
        UserAccount customer = user("customer@s8.test", Role.CUSTOMER);
        UserAccount manager = user("manager@s8.test", Role.MANAGER);
        customerId = customer.getId();
        managerId = manager.getId();
        customerToken = login(customer);
        managerToken = login(manager);
        JsonNode draft = parse(mvc.perform(post("/api/v1/tickets")
                        .header("Authorization", bearer(customerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("kind", kind, "title", "S8 request"))))
                .andExpect(status().isCreated()));
        ticketId = UUID.fromString(draft.get("id").asString());
        return draft;
    }

    private UserAccount user(String email, Role role) {
        return users.saveAndFlush(
                new UserAccount(email, "S8 user", admin.getPasswordHash(), Set.of(role), clock.instant()));
    }

    private void prepareField() {
        fieldId = UUID.randomUUID();
        db.update("""
                INSERT INTO public.fields
                    (id, customer_id, name, boundary_source, declared_area_m2, area_source,
                     created_by, updated_by, created_at, updated_at, verified_at)
                VALUES (?, ?, 'Field', 'NONE', 100, 'MANUAL', ?, ?, now(), now(), now())
                """, fieldId, customerId, managerId, managerId);
    }

    private ResultActions saveMission(long version, Map<String, Object> parameters) throws Exception {
        return draft(version, "mission", mission(parameters));
    }

    private Map<String, Object> mission(Map<String, Object> parameters) {
        return Map.of(
                "fieldId",
                fieldId,
                "missionTypeId",
                missionType,
                "objective",
                "Spray crop",
                "requestedStartAt",
                MissionSlot.MORNING.startsAt(missionDay()),
                "requestedEndAt",
                MissionSlot.MORNING.endsAt(missionDay()),
                "parameters",
                parameters);
    }

    private LocalDate missionDay() {
        return LocalDate.now(clock.withZone(MissionSlot.ZONE)).plusDays(1);
    }

    private ResultActions saveField(long version) throws Exception {
        return draft(
                version,
                "field",
                Map.of("action", "UPDATE", "targetFieldId", fieldId, "name", "Updated field", "declaredAreaM2", 200));
    }

    private ResultActions draft(long version, String type, Map<String, Object> details) throws Exception {
        return mvc.perform(put(path() + "/draft")
                .header("Authorization", bearer(customerToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("version", version, "title", "S8 request", type, details))));
    }

    private ResultActions upload(long version, String bytes) throws Exception {
        return mvc.perform(post(path() + "/attachments")
                .param("version", Long.toString(version))
                .param("fileName", "proof.pdf")
                .header("Authorization", bearer(customerToken))
                .contentType(MediaType.APPLICATION_PDF)
                .content(bytes));
    }

    private ResultActions action(String token, long version, String operation, Map<String, Object> extra)
            throws Exception {
        Map<String, Object> request = new LinkedHashMap<>(extra);
        request.put("action", operation);
        request.put("version", version);
        return mvc.perform(post(path() + "/actions")
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(request)));
    }

    private JsonNode done(String token, long version, String operation, String state, Map<String, Object> extra)
            throws Exception {
        return parse(action(token, version, operation, extra)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(state)));
    }

    private JsonNode saved(ResultActions response) throws Exception {
        return parse(response.andExpect(status().isOk()));
    }

    private JsonNode parse(ResultActions response) throws Exception {
        return read(response.andReturn().getResponse().getContentAsString());
    }

    private long version(JsonNode response) {
        return response.get("version").asLong();
    }

    private String path() {
        return "/api/v1/tickets/" + ticketId;
    }
}
