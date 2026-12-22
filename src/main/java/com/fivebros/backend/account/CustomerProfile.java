package com.fivebros.backend.account;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Hồ sơ khách hàng gắn 1-1 với tài khoản có role CUSTOMER (ERD V3, bảng customer_profiles).
 *
 * <p>Phiếu yêu cầu, gán trang trại và thông báo cho khách đều trỏ vào user_id của bảng này, nên hồ sơ được
 * tạo cùng giao dịch với tài khoản và tài khoản khách không được đổi sang role khác.
 */
@Entity
@Table(name = "customer_profiles")
public class CustomerProfile {

    @Id
    @Column(name = "user_id")
    private UUID userId;

    @Column(nullable = false, columnDefinition = "text")
    private String displayName;

    @Column(columnDefinition = "text")
    private String phone;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    protected CustomerProfile() {}

    public CustomerProfile(UUID userId, String displayName, String phone, Instant now) {
        this.userId = userId;
        this.displayName = displayName;
        this.phone = phone;
        this.createdAt = now;
    }

    public void update(String displayName, String phone) {
        this.displayName = displayName;
        this.phone = phone;
    }

    public UUID getUserId() {
        return userId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getPhone() {
        return phone;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
