package com.fivebros.backend.notification;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "internal_notifications")
public class InternalNotification {
    @Id
    UUID id;

    @Column(nullable = false)
    UUID recipientId;

    @Column(nullable = false, columnDefinition = "text")
    String eventCode;

    UUID ticketId;

    UUID recordId;

    UUID assessmentId;

    @Column(nullable = false, columnDefinition = "text")
    String message;

    @Column(nullable = false)
    Instant createdAt;

    Instant readAt;
}
