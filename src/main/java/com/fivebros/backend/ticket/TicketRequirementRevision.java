package com.fivebros.backend.ticket;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "ticket_requirement_revisions")
@IdClass(TicketRequirementRevision.Key.class)
public class TicketRequirementRevision {
    @Id
    UUID ticketId;

    @Id
    int revisionNo;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    String termsSnapshot;

    @Column(nullable = false)
    UUID proposedBy;

    @Column(nullable = false)
    Instant proposedAt;

    @Column(columnDefinition = "text")
    String customerResponse;

    @Column(columnDefinition = "text")
    String responseEvidence;

    Instant respondedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "text")
    RequirementRevisionStatus revisionStatus;

    UUID fieldId;

    UUID missionTypeId;

    @Column(columnDefinition = "text")
    String objective;

    @JdbcTypeCode(SqlTypes.JSON)
    String targetAreaGeojson;

    BigDecimal payloadKg;

    Instant requestedStartAt;

    Instant requestedEndAt;

    UUID confirmedBy;

    UUID appliedBy;

    Instant appliedAt;

    @Column(columnDefinition = "text")
    String changeReason;

    BigDecimal targetAreaM2;

    Instant submittedForConfirmationAt;

    UUID confirmationRequestedBy;

    public record Key(UUID ticketId, int revisionNo) implements Serializable {}
}
