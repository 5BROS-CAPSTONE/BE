package com.fivebros.backend.planning;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "planning_runs")
public class PlanningRun {
    @Id
    UUID id;

    @Column(nullable = false)
    UUID ticketId;

    UUID existingRecordId;

    @Column(nullable = false)
    int requirementRevisionNo;

    @Column(nullable = false)
    UUID operatingConfigId;

    @Column(nullable = false)
    UUID requestedBy;

    @Column(nullable = false)
    LocalDate targetDate;

    @Column(nullable = false, columnDefinition = "text")
    String departureMode;

    UUID stationId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    String takeoffGeojson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    String landingGeojson;

    @Column(nullable = false, columnDefinition = "text")
    String status;

    @Column(columnDefinition = "text")
    String reason;

    @Column(nullable = false)
    Instant createdAt;

    UUID selectedTimeOptionId;

    UUID acceptedDroneOptionId;

    UUID acceptedOperatorOptionId;

    UUID acceptedBy;

    Instant acceptedAt;

    UUID previousRecordId;

    @JdbcTypeCode(SqlTypes.JSON)
    String draftScopeGeojson;

    BigDecimal draftScopeAreaM2;
}
