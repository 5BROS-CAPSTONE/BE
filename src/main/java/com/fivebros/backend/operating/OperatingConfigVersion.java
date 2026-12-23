package com.fivebros.backend.operating;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Một phiên bản thiết lập vận hành (CFG-03). Kế hoạch bay và lần đánh giá trỏ tới phiên bản đã dùng, nên bản cũ
 * không bao giờ bị sửa số, chỉ được đánh dấu ngừng áp dụng.
 */
@Entity
@Table(name = "operating_config_versions")
public class OperatingConfigVersion {

    @Id
    UUID id;

    @Column(nullable = false, updatable = false)
    int versionNo;

    @Column(nullable = false, updatable = false)
    int weatherTtlMinutes;

    @Column(nullable = false, updatable = false)
    int socTtlMinutes;

    @Column(nullable = false, updatable = false)
    int sohMaxAgeDays;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    String operatingParameters;

    @Column(length = 300, updatable = false)
    String reason;

    @Column(nullable = false, updatable = false)
    UUID createdBy;

    @Column(nullable = false, updatable = false)
    Instant createdAt;

    Instant activatedAt;

    Instant retiredAt;

    protected OperatingConfigVersion() {}

    OperatingConfigVersion(int versionNo, UUID createdBy, Instant now) {
        this.id = UUID.randomUUID();
        this.versionNo = versionNo;
        this.createdBy = createdBy;
        this.createdAt = now;
        this.activatedAt = now;
    }
}
