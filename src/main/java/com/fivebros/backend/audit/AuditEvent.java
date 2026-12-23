package com.fivebros.backend.audit;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.fivebros.backend.security.Role;

/** Một dòng nhật ký thao tác. Chỉ thêm, không sửa: entity đánh dấu Immutable và không có API sửa hay xoá. */
@Entity
@Immutable
@Table(name = "audit_events")
public class AuditEvent {

    @Id
    private UUID id;

    private UUID actorId;

    /** Vai trò của người thao tác tại lúc thao tác. Null khi chưa đăng nhập, hệ thống tự làm, hoặc dòng cũ. */
    @Enumerated(EnumType.STRING)
    @Column(columnDefinition = "text")
    private Role actorRole;

    private UUID ticketId;

    @Column(nullable = false, columnDefinition = "text")
    private String entityType;

    @Column(nullable = false, columnDefinition = "text")
    private String entityKey;

    @Column(nullable = false, columnDefinition = "text")
    private String actionCode;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "before_data")
    private String before;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "after_data")
    private String after;

    @Column(columnDefinition = "text")
    private String reason;

    @Column(nullable = false)
    private Instant occurredAt;

    private UUID operationId;

    protected AuditEvent() {}

    AuditEvent(
            UUID actorId,
            Role actorRole,
            UUID ticketId,
            String entityType,
            String entityKey,
            String actionCode,
            String before,
            String after,
            String reason,
            Instant occurredAt) {
        this.id = UUID.randomUUID();
        this.actorId = actorId;
        this.actorRole = actorRole;
        this.ticketId = ticketId;
        this.entityType = entityType;
        this.entityKey = entityKey;
        this.actionCode = actionCode;
        this.before = before;
        this.after = after;
        this.reason = reason;
        this.occurredAt = occurredAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getActorId() {
        return actorId;
    }

    public Role getActorRole() {
        return actorRole;
    }

    public UUID getTicketId() {
        return ticketId;
    }

    public String getEntityType() {
        return entityType;
    }

    public String getEntityKey() {
        return entityKey;
    }

    public String getActionCode() {
        return actionCode;
    }

    public String getBefore() {
        return before;
    }

    public String getAfter() {
        return after;
    }

    public String getReason() {
        return reason;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }
}
