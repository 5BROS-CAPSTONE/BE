package com.fivebros.backend.notification;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.common.PageResponse;

@Service
public class InternalNotificationService {
    private final JdbcClient jdbc;

    public InternalNotificationService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Notification(
            UUID id,
            String eventCode,
            UUID ticketId,
            UUID recordId,
            UUID assessmentId,
            String message,
            Instant createdAt,
            Instant readAt) {}

    @Transactional(readOnly = true)
    public PageResponse<Notification> list(UUID recipient, int page, int size) {
        PageRequest request = PageRequest.of(page, size);
        var items = jdbc.sql("""
                SELECT id, event_code, ticket_id, record_id, assessment_id, message, created_at, read_at
                FROM internal_notifications WHERE recipient_id = :recipient
                ORDER BY created_at DESC, id LIMIT :size OFFSET :offset
                """)
                .param("recipient", recipient)
                .param("size", size)
                .param("offset", request.getOffset())
                .query((rs, row) -> {
                    Timestamp readAt = rs.getTimestamp("read_at");
                    return new Notification(
                            rs.getObject("id", UUID.class),
                            rs.getString("event_code"),
                            rs.getObject("ticket_id", UUID.class),
                            rs.getObject("record_id", UUID.class),
                            rs.getObject("assessment_id", UUID.class),
                            rs.getString("message"),
                            rs.getTimestamp("created_at").toInstant(),
                            readAt == null ? null : readAt.toInstant());
                })
                .list();
        long count = jdbc.sql("SELECT count(*) FROM internal_notifications WHERE recipient_id = :recipient")
                .param("recipient", recipient)
                .query(Long.class)
                .single();
        return PageResponse.from(new PageImpl<>(items, request, count));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void create(
            UUID recipient, String event, UUID ticket, UUID record, UUID assessment, String message, Instant now) {
        jdbc.sql("""
                INSERT INTO internal_notifications
                    (id, recipient_id, event_code, ticket_id, record_id, assessment_id, message, created_at)
                VALUES (:id, :recipient, :event, :ticket, :record, :assessment, :message, :now)
                """)
                .param("id", UUID.randomUUID())
                .param("recipient", recipient)
                .param("event", event)
                .param("ticket", ticket)
                .param("record", record)
                .param("assessment", assessment)
                .param("message", message)
                .param("now", Timestamp.from(now))
                .update();
    }
}
