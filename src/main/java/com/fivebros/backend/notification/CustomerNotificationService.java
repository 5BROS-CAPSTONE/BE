package com.fivebros.backend.notification;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.audit.AuditCodes;
import com.fivebros.backend.audit.AuditService;
import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.common.error.ApiException;

@Service
public class CustomerNotificationService {
    private final JdbcClient jdbc;
    private final AuditService audit;
    private final Clock clock;

    public CustomerNotificationService(JdbcClient jdbc, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    /** FE dịch eventCode thành câu tiếng Việt, giống nhật ký. */
    public record Notification(
            UUID id,
            String eventCode,
            UUID ticketId,
            String ticketCode,
            String ticketTitle,
            String ticketKind,
            Instant createdAt,
            Instant readAt) {}

    public record UnreadCount(long unread) {}

    @Transactional(readOnly = true)
    public PageResponse<Notification> list(UUID customer, int page, int size) {
        PageRequest request = PageRequest.of(page, size);
        var items = jdbc.sql("""
                SELECT n.id, n.event_code, n.ticket_id, t.code, t.title, t.ticket_type, n.created_at, n.read_at
                FROM customer_notifications n JOIN tickets t ON t.id = n.ticket_id
                WHERE n.recipient_id = :customer
                ORDER BY n.created_at DESC, n.id LIMIT :size OFFSET :offset
                """)
                .param("customer", customer)
                .param("size", size)
                .param("offset", request.getOffset())
                .query((rs, row) -> {
                    Timestamp readAt = rs.getTimestamp("read_at");
                    return new Notification(
                            rs.getObject("id", UUID.class),
                            rs.getString("event_code"),
                            rs.getObject("ticket_id", UUID.class),
                            rs.getString("code"),
                            rs.getString("title"),
                            rs.getString("ticket_type"),
                            rs.getTimestamp("created_at").toInstant(),
                            readAt == null ? null : readAt.toInstant());
                })
                .list();
        long total = jdbc.sql("SELECT count(*) FROM customer_notifications WHERE recipient_id = :customer")
                .param("customer", customer)
                .query(Long.class)
                .single();
        return PageResponse.from(new PageImpl<>(items, request, total));
    }

    @Transactional(readOnly = true)
    public UnreadCount unread(UUID customer) {
        return new UnreadCount(
                jdbc.sql("""
                SELECT count(*) FROM customer_notifications WHERE recipient_id = :customer AND read_at IS NULL
                """).param("customer", customer).query(Long.class).single());
    }

    /** Giữ thời điểm đọc lần đầu. Thông báo của người khác coi như không tồn tại. */
    @Transactional
    public void markRead(UUID customer, UUID id) {
        UUID ticket = jdbc.sql("""
                UPDATE customer_notifications SET read_at = COALESCE(read_at, :now)
                WHERE id = :id AND recipient_id = :customer RETURNING ticket_id
                """)
                .param("now", Timestamp.from(clock.instant()))
                .param("id", id)
                .param("customer", customer)
                .query(UUID.class)
                .optional()
                .orElseThrow(() ->
                        new ApiException(HttpStatus.NOT_FOUND, "NOTIFICATION_NOT_FOUND", "Notification was not found"));
        audit.recordForTicket(
                ticket, customer, AuditCodes.Entity.NOTIFICATION, id, AuditCodes.Action.MARK_READ, null, null, null);
    }
}
