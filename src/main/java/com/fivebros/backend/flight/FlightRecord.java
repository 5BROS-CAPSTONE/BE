package com.fivebros.backend.flight;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "flight_records")
public class FlightRecord {
    @Id
    UUID id;

    @Column(nullable = false)
    UUID ticketId;

    @Column(nullable = false)
    int attemptNo;

    UUID previousRecordId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    FlightRecordStatus status;

    @Column(nullable = false)
    Instant createdAt;

    @JdbcTypeCode(SqlTypes.JSON)
    String scopeGeojson;

    BigDecimal scopeAreaM2;

    @Column(nullable = false)
    UUID createdBy;

    @Column(columnDefinition = "text")
    String creationReason;
}
