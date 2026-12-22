package com.fivebros.backend.ticket;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "tickets")
public class Ticket {
    @Id
    UUID id;

    @Column(nullable = false, columnDefinition = "text")
    String code;

    @Column(nullable = false, columnDefinition = "text")
    String title;

    @Column(nullable = false)
    UUID createdBy;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    TicketStatus status;

    @Column(nullable = false)
    Instant createdAt;

    Instant closedAt;

    @Column(nullable = false, length = 32)
    String ticketType;

    @Column(nullable = false, length = 32)
    String source;

    UUID customerId;

    UUID assignedManagerId;

    UUID currentAssigneeId;

    @Column(length = 32)
    String resolutionOutcome;

    @Column(columnDefinition = "text")
    String resolutionReason;

    UUID submitRequestId;

    Instant submittedAt;

    Instant acceptedAt;

    UUID resolvedBy;

    Instant resolvedAt;

    UUID acceptedBy;

    UUID closedBy;

    @JdbcTypeCode(SqlTypes.JSON)
    String resolvedWorkScopeGeojson;

    @JdbcTypeCode(SqlTypes.JSON)
    String remainingScopeGeojsonAtResolution;

    @Version
    @Column(nullable = false)
    long version;

    @Column(nullable = false)
    Instant updatedAt;

    UUID updatedBy;
}
