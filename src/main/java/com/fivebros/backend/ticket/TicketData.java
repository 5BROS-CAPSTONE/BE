package com.fivebros.backend.ticket;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.fivebros.backend.area.dto.BoundaryPreview;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.ticket.dto.TicketDtos.Assignee;
import com.fivebros.backend.ticket.dto.TicketDtos.Attachment;
import com.fivebros.backend.ticket.dto.TicketDtos.Cancellation;
import com.fivebros.backend.ticket.dto.TicketDtos.CancellationStatus;
import com.fivebros.backend.ticket.dto.TicketDtos.Comment;
import com.fivebros.backend.ticket.dto.TicketDtos.CustomerTask;
import com.fivebros.backend.ticket.dto.TicketDtos.Event;
import com.fivebros.backend.ticket.dto.TicketDtos.FieldAction;
import com.fivebros.backend.ticket.dto.TicketDtos.FieldInput;
import com.fivebros.backend.ticket.dto.TicketDtos.FieldView;
import com.fivebros.backend.ticket.dto.TicketDtos.Kind;
import com.fivebros.backend.ticket.dto.TicketDtos.Labels;
import com.fivebros.backend.ticket.dto.TicketDtos.TicketField;

@Repository
class TicketData {
    static final long IMAGE_LIMIT_BYTES = 10_000_000;
    static final int DOCUMENT_LIMIT_COUNT = 10;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    TicketData(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    record CustomerOption(UUID id, String name, String phoneSuffix) {}

    List<CustomerOption> customers(String phone, UUID id) {
        return db.query(
                """
                SELECT u.id, COALESCE(NULLIF(trim(c.display_name), ''), u.full_name),
                       CASE WHEN length(phone.digits) >= 8 THEN right(phone.digits, 4) END
                FROM public.user_accounts u
                JOIN public.user_roles r ON r.user_id = u.id AND r.role = 'CUSTOMER'
                LEFT JOIN public.customer_profiles c ON c.user_id = u.id
                CROSS JOIN LATERAL (
                    SELECT regexp_replace(c.phone, '[^0-9]', '', 'g') AS digits
                ) phone
                WHERE u.status = 'ACTIVE'
                  AND (CAST(? AS uuid) IS NULL OR u.id = ?)
                  AND (? = '' OR phone.digits = ?)
                ORDER BY 2, u.id
                """,
                (rs, row) -> new CustomerOption(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)),
                id,
                id,
                phone,
                phone);
    }

    void ensureCustomerProfile(UUID customer) {
        db.update("""
                INSERT INTO public.customer_profiles (user_id, display_name, created_at)
                SELECT id, full_name, created_at FROM public.user_accounts WHERE id = ?
                ON CONFLICT (user_id) DO NOTHING
                """, customer);
    }

    boolean eligibleField(UUID id, UUID customer) {
        return ownedActiveField(id, customer).isPresent();
    }

    record CustomerFieldGeometry(String boundary, BigDecimal declaredAreaM2) {}

    Optional<CustomerFieldGeometry> ownedActiveField(UUID field, UUID customer) {
        return db
                .query(
                        """
                SELECT boundary_geojson, declared_area_m2 FROM public.fields
                WHERE id = ? AND customer_id = ? AND deactivated_at IS NULL
                """,
                        (rs, row) -> new CustomerFieldGeometry(rs.getString(1), rs.getBigDecimal(2)),
                        field,
                        customer)
                .stream()
                .findFirst();
    }

    /** Người nhận phiếu được: Manager khác hoặc Expert đang hoạt động, trừ chính người đang giao. */
    List<Assignee> assignees(UUID actor) {
        return db.query(
                """
                SELECT u.id, u.full_name, r.role
                FROM public.user_accounts u JOIN public.user_roles r ON r.user_id = u.id
                WHERE u.status = 'ACTIVE' AND u.id <> ? AND r.role IN ('MANAGER', 'EXPERT')
                ORDER BY r.role DESC, u.full_name, u.id
                """,
                (rs, row) -> new Assignee(rs.getObject(1, UUID.class), rs.getString(2), Role.valueOf(rs.getString(3))),
                actor);
    }

    /** Lần thu hồi này đã được ghi nhận, dùng khi người dùng bấm lại vì mạng chậm. */
    boolean recalled(UUID ticket, UUID actor, UUID request) {
        return exists("""
                SELECT EXISTS (SELECT 1 FROM public.ticket_events
                    WHERE ticket_id = ? AND actor_id = ? AND event_type = 'RECALL' AND payload->>'requestId' = ?)
                """, ticket, actor, request.toString());
    }

    /** Người gần nhất chuyển phiếu cho khách: yêu cầu bổ sung, đề xuất thay đổi hoặc gửi kết quả. */
    Optional<UUID> lastSentToCustomerBy(UUID ticket) {
        return db.queryForList("""
                SELECT actor_id FROM public.ticket_events
                WHERE ticket_id = ? AND event_type IN ('REQUEST_INFORMATION', 'PROPOSE_CHANGE', 'RESOLVE')
                  AND actor_id IS NOT NULL
                ORDER BY occurred_at DESC LIMIT 1
                """, UUID.class, ticket).stream().findFirst();
    }

    /** Lấy một lần cho cả trang, để danh sách không phải hỏi database theo từng phiếu. */
    Map<UUID, Labels> labels(Collection<UUID> ids, boolean customer) {
        if (ids.isEmpty()) return Map.of();
        Map<UUID, Labels> labels = new HashMap<>();
        db.query(
                """
                SELECT t.id, COALESCE(c.display_name, cu.full_name) AS customer_name, m.full_name AS manager_name,
                       CASE WHEN t.current_assignee_id = t.customer_id THEN COALESCE(c.display_name, cu.full_name)
                            ELSE a.full_name END AS assignee_name,
                       COALESCE(req.field_id, fr.target_field_id, fr.created_field_id) AS field_id,
                       COALESCE(f.name, fr.proposed_name) AS field_name, req.requested_start_at, req.requested_end_at,
                       t.updated_at, seen.occurred_at AS seen_at, ar.role AS assignee_role,
                       req.mission_type_id, mt.code AS mission_type_code, mt.name AS mission_type_name,
                       fr.action AS field_action,
                       COALESCE(f.computed_area_m2, f.declared_area_m2, fr.proposed_area_m2) AS field_area,
                       CASE WHEN t.status <> 'NEEDS_INFO' THEN NULL
                            WHEN pending.ticket_id IS NOT NULL THEN 'CHANGE' ELSE 'INFORMATION' END AS customer_task,
                       CASE WHEN t.status <> 'NEEDS_INFO' THEN NULL
                            WHEN pending.ticket_id IS NOT NULL THEN pending.change_reason
                            ELSE asked.content END AS customer_task_reason,
                       cancel.reason AS cancellation_reason
                FROM public.tickets t
                LEFT JOIN public.customer_profiles c ON c.user_id = t.customer_id
                LEFT JOIN public.user_accounts cu ON cu.id = t.customer_id
                LEFT JOIN public.user_accounts m ON m.id = t.assigned_manager_id
                LEFT JOIN public.user_accounts a ON a.id = t.current_assignee_id
                LEFT JOIN LATERAL (
                    SELECT r.role FROM public.user_roles r WHERE r.user_id = t.current_assignee_id
                    ORDER BY r.role LIMIT 1
                ) ar ON true
                LEFT JOIN public.field_requests fr ON fr.ticket_id = t.id
                LEFT JOIN LATERAL (
                    SELECT r.field_id, r.requested_start_at, r.requested_end_at, r.mission_type_id
                    FROM public.ticket_requirement_revisions r
                    WHERE r.ticket_id = t.id AND r.revision_status IN ('APPLIED', 'DRAFT')
                    ORDER BY r.revision_status = 'APPLIED' DESC, r.revision_no DESC LIMIT 1
                ) req ON true
                LEFT JOIN LATERAL (
                    SELECT r.ticket_id, r.change_reason FROM public.ticket_requirement_revisions r
                    WHERE r.ticket_id = t.id AND r.revision_status = 'WAITING_CUSTOMER'
                    ORDER BY r.revision_no DESC LIMIT 1
                ) pending ON true
                LEFT JOIN LATERAL (
                    SELECT e.payload->>'content' AS content FROM public.ticket_events e
                    WHERE e.ticket_id = t.id AND e.event_type = 'REQUEST_INFORMATION'
                    ORDER BY e.occurred_at DESC LIMIT 1
                ) asked ON true
                LEFT JOIN LATERAL (
                    SELECT max(e.occurred_at) AS occurred_at FROM public.ticket_events e
                    WHERE e.ticket_id = t.id AND e.customer_visible AND e.event_type <> 'ASSIGN'
                ) seen ON true
                LEFT JOIN LATERAL (
                    SELECT r.reason FROM public.ticket_cancellation_requests r
                    WHERE r.ticket_id = t.id AND r.decision IS NULL LIMIT 1
                ) cancel ON true
                LEFT JOIN public.mission_types mt ON mt.id = req.mission_type_id
                LEFT JOIN public.fields f
                    ON f.id = COALESCE(req.field_id, fr.target_field_id, fr.created_field_id)
                WHERE t.id = ANY (?)
                """,
                statement -> statement.setArray(1, statement.getConnection().createArrayOf("uuid", ids.toArray())),
                rs -> {
                    String role = rs.getString("assignee_role");
                    String action = rs.getString("field_action");
                    String task = rs.getString("customer_task");
                    Instant updatedAt = instant(rs, "updated_at");
                    Instant seenAt = instant(rs, "seen_at");
                    labels.put(
                            rs.getObject("id", UUID.class),
                            new Labels(
                                    rs.getString("customer_name"),
                                    rs.getString("manager_name"),
                                    rs.getString("assignee_name"),
                                    rs.getObject("field_id", UUID.class),
                                    rs.getString("field_name"),
                                    instant(rs, "requested_start_at"),
                                    instant(rs, "requested_end_at"),
                                    customer && seenAt != null ? seenAt : updatedAt,
                                    role == null ? null : Role.valueOf(role),
                                    rs.getObject("mission_type_id", UUID.class),
                                    rs.getString("mission_type_code"),
                                    rs.getString("mission_type_name"),
                                    action == null ? null : FieldAction.valueOf(action),
                                    rs.getBigDecimal("field_area"),
                                    task == null ? null : CustomerTask.valueOf(task),
                                    rs.getString("customer_task_reason"),
                                    rs.getString("cancellation_reason")));
                });
        return labels;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    Optional<TicketField> currentField(UUID field) {
        if (field == null) return Optional.empty();
        return db
                .query(
                        """
                SELECT id, name, address_text, boundary_geojson, COALESCE(computed_area_m2, declared_area_m2),
                       deactivated_at IS NULL, version
                FROM public.fields WHERE id = ?
                """,
                        (rs, row) -> {
                            String boundary = rs.getString(4);
                            return new TicketField(
                                    rs.getObject(1, UUID.class),
                                    rs.getString(2),
                                    rs.getString(3),
                                    boundary == null ? null : json.readTree(boundary),
                                    rs.getBigDecimal(5),
                                    rs.getBoolean(6),
                                    rs.getLong(7));
                        },
                        field)
                .stream()
                .findFirst();
    }

    /** Số chạy riêng cho từng loại phiếu; database cấp nên hai người tạo cùng lúc không trùng mã. */
    String nextCode(Kind kind) {
        boolean mission = kind == Kind.MISSION_REQUEST;
        Long number = db.queryForObject(
                mission
                        ? "SELECT nextval('public.mission_ticket_code_seq')"
                        : "SELECT nextval('public.field_ticket_code_seq')",
                Long.class);
        return "%s-%06d".formatted(mission ? "NV" : "CD", number);
    }

    /** Cánh đồng đã được sửa theo phiếu thì hủy phiếu không trả lại được như cũ. */
    boolean fieldWorkRecorded(UUID ticket) {
        return exists("""
                SELECT EXISTS (SELECT 1 FROM public.field_requests WHERE ticket_id = ?
                        AND (verified_at IS NOT NULL OR created_field_id IS NOT NULL))
                    OR EXISTS (SELECT 1 FROM public.ticket_events WHERE ticket_id = ?
                        AND event_type = 'FIELD_EXECUTED')
                """, ticket, ticket);
    }

    void addCancellation(UUID id, Ticket ticket, UUID customer, String reason, Instant time) {
        db.update("""
                INSERT INTO public.ticket_cancellation_requests (id, ticket_id, requested_by, reason, requested_at)
                VALUES (?, ?, ?, ?, ?)
                """, id, ticket.id, customer, reason, Timestamp.from(time));
    }

    void decideCancellation(UUID id, UUID manager, boolean approved, String reason, Instant time) {
        db.update(
                """
                UPDATE public.ticket_cancellation_requests
                SET decision = ?, decided_by = ?, decided_at = ?, decision_reason = ? WHERE id = ?
                """,
                (approved ? CancellationStatus.APPROVED : CancellationStatus.REJECTED).name(),
                manager,
                Timestamp.from(time),
                reason,
                id);
    }

    Optional<Cancellation> pendingCancellation(UUID ticket) {
        return cancellations(ticket).stream()
                .filter(request -> request.status() == CancellationStatus.PENDING)
                .findFirst();
    }

    List<Cancellation> cancellations(UUID ticket) {
        return db.query(
                """
                SELECT id, decision, reason, requested_at, decided_at, decision_reason
                FROM public.ticket_cancellation_requests WHERE ticket_id = ? ORDER BY requested_at DESC, id
                """,
                (rs, row) -> {
                    String decision = rs.getString(2);
                    Timestamp decidedAt = rs.getTimestamp(5);
                    return new Cancellation(
                            rs.getObject(1, UUID.class),
                            decision == null ? CancellationStatus.PENDING : CancellationStatus.valueOf(decision),
                            rs.getString(3),
                            rs.getTimestamp(4).toInstant(),
                            decidedAt == null ? null : decidedAt.toInstant(),
                            rs.getString(6));
                },
                ticket);
    }

    long fieldExecutionCycle(UUID ticket) {
        return db.queryForObject("""
                SELECT count(*) FROM public.ticket_events WHERE ticket_id = ? AND event_type = 'RESOLVE'
                """, Long.class, ticket);
    }

    boolean fieldExecuted(UUID ticket, long cycle) {
        return exists("""
                SELECT EXISTS (SELECT 1 FROM public.ticket_events WHERE ticket_id = ?
                    AND event_type = 'FIELD_EXECUTED' AND payload->>'cycle' = ?)
                """, ticket, String.valueOf(cycle));
    }

    void linkCreatedField(UUID ticket, UUID field) {
        db.update("UPDATE public.field_requests SET created_field_id = ? WHERE ticket_id = ?", field, ticket);
    }

    Optional<JsonNode> missionSchema(UUID id) {
        return db.query("""
                SELECT required_field_schema::text FROM public.mission_types WHERE id = ? AND is_active
                """, (rs, row) -> json.readTree(rs.getString(1)), id).stream()
                .findFirst();
    }

    int documentCount(UUID ticket, UUID customer) {
        return db.queryForObject("""
                SELECT count(*) FROM public.ticket_attachments a JOIN public.ticket_messages m ON m.id = a.message_id
                WHERE m.ticket_id = ? AND (m.author_id = ? OR m.author_id = (
                    SELECT created_by FROM public.tickets WHERE id = m.ticket_id AND ticket_type = 'FIELD_REQUEST'))
                  AND a.mime_type IN ('application/pdf', 'image/jpeg', 'image/png')
                  AND a.size_bytes > 0
                  AND NOT EXISTS (
                      SELECT 1 FROM public.ticket_events e WHERE e.ticket_id = m.ticket_id
                      AND e.event_type IN ('FIELD_DOCUMENT_REMOVED', 'DOCUMENT_REMOVED') AND e.payload->>'attachmentId' = a.id::text
                  )
                """, Integer.class, ticket, customer);
    }

    Optional<FieldView> field(UUID ticket) {
        return db
                .query(
                        """
                SELECT action, target_field_id, proposed_name, proposed_address,
                       proposed_boundary_geojson::text, proposed_area_m2, created_field_id, deactivation_reason
                FROM public.field_requests WHERE ticket_id = ?
                """,
                        (rs, row) -> {
                            String action = rs.getString(1);
                            String boundary = rs.getString(5);
                            return new FieldView(
                                    action == null ? null : FieldAction.valueOf(action),
                                    rs.getObject(2, UUID.class),
                                    rs.getString(3),
                                    rs.getString(4),
                                    boundary == null ? null : json.readTree(boundary),
                                    rs.getBigDecimal(6),
                                    rs.getObject(7, UUID.class),
                                    rs.getString(8));
                        },
                        ticket)
                .stream()
                .findFirst();
    }

    void saveField(UUID id, FieldInput input, BoundaryPreview preview) {
        String boundary = preview == null ? null : json.writeValueAsString(preview.boundary());
        db.update(
                """
                INSERT INTO public.field_requests (
                    ticket_id, action, target_field_id, proposed_name, proposed_address,
                    proposed_boundary_geojson, proposed_area_m2, deactivation_reason
                ) VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?)
                ON CONFLICT (ticket_id) DO UPDATE SET
                    action = EXCLUDED.action, target_field_id = EXCLUDED.target_field_id,
                    proposed_name = COALESCE(EXCLUDED.proposed_name, field_requests.proposed_name),
                    proposed_address = COALESCE(EXCLUDED.proposed_address, field_requests.proposed_address),
                    proposed_boundary_geojson = CASE WHEN EXCLUDED.proposed_area_m2 IS NOT NULL THEN EXCLUDED.proposed_boundary_geojson
                        ELSE COALESCE(EXCLUDED.proposed_boundary_geojson, field_requests.proposed_boundary_geojson) END,
                    proposed_area_m2 = COALESCE(EXCLUDED.proposed_area_m2, field_requests.proposed_area_m2),
                    deactivation_reason = COALESCE(EXCLUDED.deactivation_reason, field_requests.deactivation_reason)
                """,
                id,
                input.action().name(),
                input.targetFieldId(),
                input.name(),
                input.address(),
                boundary,
                preview == null ? input.declaredAreaM2() : preview.computedAreaM2(),
                input.deactivationReason());
    }

    UUID event(Ticket ticket, UUID actor, UUID recipient, String type, String reason, JsonNode details, Instant time) {
        return event(ticket, actor, recipient, type, reason, details, time, true);
    }

    UUID event(
            Ticket ticket,
            UUID actor,
            UUID recipient,
            String type,
            String reason,
            JsonNode details,
            Instant time,
            boolean customerVisible) {
        UUID id = UUID.randomUUID();
        db.update(
                """
                INSERT INTO public.ticket_events
                    (id, ticket_id, actor_id, recipient_id, event_type, reason, payload, occurred_at, customer_visible)
                VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?)
                """,
                id,
                ticket.id,
                actor,
                recipient,
                type,
                reason,
                json.writeValueAsString(details),
                Timestamp.from(time),
                customerVisible);
        return id;
    }

    /**
     * Việc giao phiếu giữa nhân viên luôn là nội bộ, kể cả dòng ghi trước khi có luật này.
     * Ngược lại, nhân viên chỉ thấy phiếu của khách từ lúc khách gửi, không thấy các bước lúc còn nháp.
     * Gửi thẳng thì lúc tạo và lúc gửi dùng chung một mã yêu cầu, nên không ai thấy dòng tạo bản nháp.
     */
    List<Event> events(UUID ticket, boolean customer) {
        return db.query(
                """
                SELECT e.id, e.event_type, e.actor_id, COALESCE(ac.display_name, a.full_name),
                       e.recipient_id, COALESCE(rc.display_name, r.full_name), e.occurred_at, e.reason, e.payload::text
                FROM public.ticket_events e
                JOIN public.tickets t ON t.id = e.ticket_id
                LEFT JOIN public.user_accounts a ON a.id = e.actor_id
                LEFT JOIN public.customer_profiles ac ON ac.user_id = e.actor_id
                LEFT JOIN public.user_accounts r ON r.id = e.recipient_id
                LEFT JOIN public.customer_profiles rc ON rc.user_id = e.recipient_id
                WHERE e.ticket_id = ? AND (NOT ? OR e.customer_visible AND e.event_type <> 'ASSIGN')
                  AND (? OR t.created_by IS DISTINCT FROM t.customer_id
                       OR e.event_type <> 'DRAFT_CREATED' AND e.occurred_at >= t.submitted_at)
                  AND (e.event_type <> 'DRAFT_CREATED' OR t.submit_request_id IS DISTINCT FROM t.id)
                ORDER BY e.occurred_at, e.id
                """,
                (rs, row) -> new Event(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getObject(3, UUID.class),
                        rs.getString(4),
                        rs.getObject(5, UUID.class),
                        rs.getString(6),
                        rs.getTimestamp(7).toInstant(),
                        rs.getString(8),
                        rs.getString(9) == null ? null : json.readTree(rs.getString(9))),
                ticket,
                customer,
                customer);
    }

    void notifyCustomer(Ticket ticket, String type, UUID eventId, Instant time) {
        if (ticket.customerId == null) {
            return;
        }
        db.update("""
                INSERT INTO public.customer_notifications
                    (id, ticket_id, recipient_id, event_code, deduplication_key, delivery_status,
                     created_at, delivery_attempt_count)
                VALUES (?, ?, ?, ?, ?, 'PENDING', ?, 0)
                """, UUID.randomUUID(), ticket.id, ticket.customerId, type, eventId.toString(), Timestamp.from(time));
    }

    void notifyStaff(Ticket ticket, UUID recipient, String type, Instant time) {
        db.update(
                """
                INSERT INTO public.internal_notifications (id, recipient_id, event_code, ticket_id, message, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                UUID.randomUUID(),
                recipient,
                type,
                ticket.id,
                "Ticket " + ticket.code + ": " + type,
                Timestamp.from(time));
    }

    Comment addComment(UUID ticket, UUID actor, boolean customer, boolean internal, String content, Instant time) {
        UUID id = UUID.randomUUID();
        db.update(
                """
                INSERT INTO public.ticket_messages (id, ticket_id, author_id, author_kind, visibility, body, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                id,
                ticket,
                actor,
                customer ? "CUSTOMER" : "INTERNAL",
                internal ? "INTERNAL" : "CUSTOMER_VISIBLE",
                content,
                Timestamp.from(time));
        return new Comment(id, actor, displayName(actor), content, internal, time);
    }

    private String displayName(UUID user) {
        return db.queryForObject("""
                SELECT COALESCE(c.display_name, u.full_name) FROM public.user_accounts u
                LEFT JOIN public.customer_profiles c ON c.user_id = u.id WHERE u.id = ?
                """, String.class, user);
    }

    /** Còn lượt đã lên lịch hoặc đang bay thì chưa có kết quả cuối cùng của cả phiếu. */
    boolean hasUnfinishedFlight(UUID ticket) {
        return exists("""
                SELECT EXISTS (SELECT 1 FROM public.flight_records
                    WHERE ticket_id = ? AND status IN ('PLANNED', 'IN_FLIGHT'))
                """, ticket);
    }

    List<Comment> comments(UUID ticket, boolean customer) {
        return db.query(
                """
                SELECT m.id, m.author_id, COALESCE(c.display_name, u.full_name), m.body,
                       m.visibility <> 'CUSTOMER_VISIBLE', m.created_at
                FROM public.ticket_messages m
                LEFT JOIN public.user_accounts u ON u.id = m.author_id
                LEFT JOIN public.customer_profiles c ON c.user_id = m.author_id
                WHERE m.ticket_id = ? AND (NOT ? OR m.visibility = 'CUSTOMER_VISIBLE')
                  AND NOT EXISTS (SELECT 1 FROM public.ticket_attachments a WHERE a.message_id = m.id)
                ORDER BY m.created_at, m.id
                """,
                (rs, row) -> new Comment(
                        rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getBoolean(5),
                        rs.getTimestamp(6).toInstant()),
                ticket,
                customer);
    }

    void addAttachment(
            UUID ticket, UUID actor, boolean owner, Attachment attachment, String mediaType, String storageKey) {
        UUID message = UUID.randomUUID();
        db.update(
                """
                INSERT INTO public.ticket_messages (id, ticket_id, author_id, author_kind, visibility, body, created_at)
                VALUES (?, ?, ?, ?, 'CUSTOMER_VISIBLE', ?, ?)
                """,
                message,
                ticket,
                actor,
                owner ? "CUSTOMER" : "INTERNAL",
                attachment.fileName(),
                Timestamp.from(attachment.uploadedAt()));
        db.update(
                """
                INSERT INTO public.ticket_attachments (id, message_id, storage_key, file_name, mime_type, size_bytes, uploaded_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                attachment.id(),
                message,
                storageKey,
                attachment.fileName(),
                mediaType,
                attachment.sizeBytes(),
                Timestamp.from(attachment.uploadedAt()));
    }

    List<Attachment> attachments(UUID ticket, boolean customer, UUID id) {
        return db.query(
                """
                SELECT a.id, a.file_name, a.size_bytes, a.uploaded_at, EXISTS (
                    SELECT 1 FROM public.ticket_events e WHERE e.ticket_id = m.ticket_id
                        AND e.event_type IN ('FIELD_DOCUMENT_REMOVED', 'DOCUMENT_REMOVED') AND e.payload->>'attachmentId' = a.id::text
                )
                FROM public.ticket_attachments a JOIN public.ticket_messages m ON m.id = a.message_id
                WHERE m.ticket_id = ? AND (NOT ? OR m.visibility = 'CUSTOMER_VISIBLE')
                  AND (CAST(? AS uuid) IS NULL OR a.id = ?)
                  AND a.mime_type IN ('application/pdf', 'image/jpeg', 'image/png')
                ORDER BY a.uploaded_at, a.id
                """,
                (rs, row) -> new Attachment(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getLong(3),
                        rs.getTimestamp(4).toInstant(),
                        rs.getBoolean(5)),
                ticket,
                customer,
                id,
                id);
    }

    String attachmentMime(UUID attachment) {
        return db.queryForObject(
                "SELECT mime_type FROM public.ticket_attachments WHERE id = ?", String.class, attachment);
    }

    private boolean exists(String sql, Object... values) {
        return Boolean.TRUE.equals(db.queryForObject(sql, Boolean.class, values));
    }
}
