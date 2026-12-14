package com.fivebros.backend.ticket;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.fivebros.backend.area.dto.BoundaryPreview;
import com.fivebros.backend.ticket.dto.TicketDtos.Attachment;
import com.fivebros.backend.ticket.dto.TicketDtos.Comment;
import com.fivebros.backend.ticket.dto.TicketDtos.Event;
import com.fivebros.backend.ticket.dto.TicketDtos.FieldAction;
import com.fivebros.backend.ticket.dto.TicketDtos.FieldInput;
import com.fivebros.backend.ticket.dto.TicketDtos.FieldView;

@Repository
class TicketData {
    private static final long PDF_LIMIT_BYTES = 20_000_000;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    TicketData(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    void ensureCustomerProfile(UUID customer) {
        db.update("""
                INSERT INTO public.customer_profiles (user_id, display_name, created_at)
                SELECT id, full_name, created_at FROM public.user_accounts WHERE id = ?
                ON CONFLICT (user_id) DO NOTHING
                """, customer);
    }

    boolean assignedToFarm(UUID customer, UUID farm) {
        return exists("""
                SELECT EXISTS (SELECT 1 FROM public.farm_assignments
                    WHERE customer_id = ? AND farm_id = ? AND ended_at IS NULL)
                """, customer, farm);
    }

    boolean eligibleField(UUID id, UUID customer, UUID farm, boolean verified) {
        return exists("""
                SELECT EXISTS (
                    SELECT 1 FROM public.fields f JOIN public.farm_assignments a ON a.farm_id = f.farm_id
                    WHERE f.id = ? AND a.customer_id = ? AND a.ended_at IS NULL AND f.deactivated_at IS NULL
                      AND (CAST(? AS uuid) IS NULL OR f.farm_id = ?)
                      AND (NOT ? OR f.verified_at IS NOT NULL)
                )
                """, id, customer, farm, farm, verified);
    }

    boolean activeManager(UUID id) {
        return exists("""
                SELECT EXISTS (
                    SELECT 1 FROM public.user_accounts u JOIN public.user_roles r ON r.user_id = u.id
                    WHERE u.id = ? AND u.status = 'ACTIVE' AND r.role = 'MANAGER'
                )
                """, id);
    }

    boolean hasWorkToReconcile(UUID ticket) {
        return exists("""
                SELECT EXISTS (SELECT 1 FROM public.flight_records WHERE ticket_id = ? AND status <> 'CANCELLED')
                    OR EXISTS (SELECT 1 FROM public.field_requests WHERE ticket_id = ?
                        AND (verified_at IS NOT NULL OR created_field_id IS NOT NULL))
                """, ticket, ticket);
    }

    Optional<JsonNode> missionSchema(UUID id) {
        return db.query("""
                SELECT required_field_schema::text FROM public.mission_types WHERE id = ? AND is_active
                """, (rs, row) -> json.readTree(rs.getString(1)), id).stream()
                .findFirst();
    }

    boolean hasUploadedPdf(UUID ticket, UUID customer) {
        return exists("""
                SELECT EXISTS (
                    SELECT 1 FROM public.ticket_attachments a JOIN public.ticket_messages m ON m.id = a.message_id
                    WHERE m.ticket_id = ? AND m.author_id = ? AND a.mime_type = 'application/pdf'
                      AND a.size_bytes > 0 AND a.size_bytes < ?
                      AND NOT EXISTS (
                          SELECT 1 FROM public.ticket_events e WHERE e.ticket_id = m.ticket_id
                              AND e.event_type = 'FIELD_DOCUMENT_REMOVED' AND e.payload->>'attachmentId' = a.id::text
                      )
                )
                """, ticket, customer, PDF_LIMIT_BYTES);
    }

    Optional<FieldView> field(UUID ticket) {
        return db
                .query(
                        """
                SELECT action, farm_id, target_field_id, proposed_name, proposed_address,
                       proposed_boundary_geojson::text, proposed_area_m2, created_field_id, deactivation_reason
                FROM public.field_requests WHERE ticket_id = ?
                """,
                        (rs, row) -> {
                            String action = rs.getString(1);
                            String boundary = rs.getString(6);
                            return new FieldView(
                                    action == null ? null : FieldAction.valueOf(action),
                                    rs.getObject(2, UUID.class),
                                    rs.getObject(3, UUID.class),
                                    rs.getString(4),
                                    rs.getString(5),
                                    boundary == null ? null : json.readTree(boundary),
                                    rs.getBigDecimal(7),
                                    rs.getObject(8, UUID.class),
                                    rs.getString(9));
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
                    ticket_id, farm_id, action, target_field_id, proposed_name, proposed_address,
                    proposed_boundary_geojson, proposed_area_m2, deactivation_reason
                ) VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?)
                ON CONFLICT (ticket_id) DO UPDATE SET
                    farm_id = EXCLUDED.farm_id, action = EXCLUDED.action, target_field_id = EXCLUDED.target_field_id,
                    proposed_name = COALESCE(EXCLUDED.proposed_name, field_requests.proposed_name),
                    proposed_address = COALESCE(EXCLUDED.proposed_address, field_requests.proposed_address),
                    proposed_boundary_geojson = COALESCE(EXCLUDED.proposed_boundary_geojson, field_requests.proposed_boundary_geojson),
                    proposed_area_m2 = COALESCE(EXCLUDED.proposed_area_m2, field_requests.proposed_area_m2),
                    deactivation_reason = COALESCE(EXCLUDED.deactivation_reason, field_requests.deactivation_reason)
                """,
                id,
                input.farmId(),
                input.action().name(),
                input.targetFieldId(),
                input.name(),
                input.address(),
                boundary,
                preview == null ? null : preview.computedAreaM2(),
                input.deactivationReason());
    }

    UUID event(Ticket ticket, UUID actor, UUID recipient, String type, String reason, JsonNode details, Instant time) {
        UUID id = UUID.randomUUID();
        db.update(
                """
                INSERT INTO public.ticket_events
                    (id, ticket_id, actor_id, recipient_id, event_type, reason, payload, occurred_at, customer_visible)
                VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, true)
                """,
                id,
                ticket.id,
                actor,
                recipient,
                type,
                reason,
                json.writeValueAsString(details),
                Timestamp.from(time));
        return id;
    }

    List<Event> events(UUID ticket, boolean customer) {
        return db.query(
                """
                SELECT id, event_type, actor_id, recipient_id, occurred_at, reason, payload::text
                FROM public.ticket_events WHERE ticket_id = ? AND (NOT ? OR customer_visible)
                ORDER BY occurred_at, id
                """,
                (rs, row) -> new Event(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getObject(3, UUID.class),
                        rs.getObject(4, UUID.class),
                        rs.getTimestamp(5).toInstant(),
                        rs.getString(6),
                        rs.getString(7) == null ? null : json.readTree(rs.getString(7))),
                ticket,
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

    void notifyManager(Ticket ticket, UUID manager, String type, Instant time) {
        db.update(
                """
                INSERT INTO public.internal_notifications (id, recipient_id, event_code, ticket_id, message, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                UUID.randomUUID(),
                manager,
                type,
                ticket.id,
                "Ticket " + ticket.code + ": " + type,
                Timestamp.from(time));
    }

    Comment addComment(UUID ticket, UUID actor, boolean customer, String content, Instant time) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO public.ticket_messages (id, ticket_id, author_id, author_kind, visibility, body, created_at)
                VALUES (?, ?, ?, ?, 'CUSTOMER_VISIBLE', ?, ?)
                """, id, ticket, actor, customer ? "CUSTOMER" : "INTERNAL", content, Timestamp.from(time));
        return new Comment(id, actor, content, time);
    }

    List<Comment> comments(UUID ticket, boolean customer) {
        return db.query(
                """
                SELECT id, author_id, body, created_at FROM public.ticket_messages
                WHERE ticket_id = ? AND (NOT ? OR visibility = 'CUSTOMER_VISIBLE')
                  AND NOT EXISTS (SELECT 1 FROM public.ticket_attachments a WHERE a.message_id = ticket_messages.id)
                ORDER BY created_at, id
                """,
                (rs, row) -> new Comment(
                        rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class),
                        rs.getString(3),
                        rs.getTimestamp(4).toInstant()),
                ticket,
                customer);
    }

    void addAttachment(UUID ticket, UUID actor, Attachment attachment) {
        UUID message = UUID.randomUUID();
        db.update("""
                INSERT INTO public.ticket_messages (id, ticket_id, author_id, author_kind, visibility, body, created_at)
                VALUES (?, ?, ?, 'CUSTOMER', 'CUSTOMER_VISIBLE', ?, ?)
                """, message, ticket, actor, attachment.fileName(), Timestamp.from(attachment.uploadedAt()));
        db.update(
                """
                INSERT INTO public.ticket_attachments (id, message_id, storage_key, file_name, mime_type, size_bytes, uploaded_at)
                VALUES (?, ?, ?, ?, 'application/pdf', ?, ?)
                """,
                attachment.id(),
                message,
                attachment.id() + ".pdf",
                attachment.fileName(),
                attachment.sizeBytes(),
                Timestamp.from(attachment.uploadedAt()));
    }

    List<Attachment> attachments(UUID ticket, boolean customer, UUID id) {
        return db.query(
                """
                SELECT a.id, a.file_name, a.size_bytes, a.uploaded_at, EXISTS (
                    SELECT 1 FROM public.ticket_events e WHERE e.ticket_id = m.ticket_id
                        AND e.event_type = 'FIELD_DOCUMENT_REMOVED' AND e.payload->>'attachmentId' = a.id::text
                )
                FROM public.ticket_attachments a JOIN public.ticket_messages m ON m.id = a.message_id
                WHERE m.ticket_id = ? AND (NOT ? OR m.visibility = 'CUSTOMER_VISIBLE')
                  AND (CAST(? AS uuid) IS NULL OR a.id = ?) AND a.mime_type = 'application/pdf'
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

    private boolean exists(String sql, Object... values) {
        return Boolean.TRUE.equals(db.queryForObject(sql, Boolean.class, values));
    }
}
