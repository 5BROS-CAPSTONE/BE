package com.fivebros.backend.settings;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import com.fivebros.backend.settings.dto.UpdateSystemSettingsRequest;

/** Cấu hình chung của phần mềm (CFG-04). Bảng chỉ có một dòng, tạo sẵn trong migration. */
@Entity
@Table(name = "system_settings")
public class SystemSettings {

    static final int ID = 1;

    @Id
    private Integer id;

    @Column(nullable = false, length = 160)
    private String organizationName;

    @Column(length = 20)
    private String contactPhone;

    @Column(length = 254)
    private String contactEmail;

    @Column(nullable = false)
    private int sessionHours;

    @Column(nullable = false)
    private int loginMaxFailures;

    @Column(nullable = false)
    private int loginBlockMinutes;

    @Column(nullable = false)
    private int activationLinkHours;

    @Column(nullable = false)
    private int pdfMaxMb;

    @Column(nullable = false)
    private boolean maintenanceEnabled;

    @Column(length = 300)
    private String maintenanceMessage;

    private UUID updatedBy;

    @Column(nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;

    protected SystemSettings() {}

    void update(UpdateSystemSettingsRequest request, UUID actor, Instant now) {
        organizationName = request.organizationName().strip();
        contactPhone = blankToNull(request.contactPhone());
        contactEmail = blankToNull(request.contactEmail());
        sessionHours = request.sessionHours();
        loginMaxFailures = request.loginMaxFailures();
        loginBlockMinutes = request.loginBlockMinutes();
        activationLinkHours = request.activationLinkHours();
        pdfMaxMb = request.pdfMaxMb();
        maintenanceEnabled = request.maintenanceEnabled();
        maintenanceMessage = blankToNull(request.maintenanceMessage());
        updatedBy = actor;
        updatedAt = now;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** Phiên kéo dài tối đa bao lâu kể từ lúc đăng nhập. */
    public Duration sessionMaxAge() {
        return Duration.ofHours(sessionHours);
    }

    /** Khoảng thời gian đếm số lần sai mật khẩu, cũng là thời gian chặn dài nhất. */
    public Duration loginBlockWindow() {
        return Duration.ofMinutes(loginBlockMinutes);
    }

    public Duration activationLinkTtl() {
        return Duration.ofHours(activationLinkHours);
    }

    /** 1 MB = 1.000.000 byte, như giới hạn 20 MB trước đây. */
    public long pdfMaxBytes() {
        return pdfMaxMb * 1_000_000L;
    }

    public String getOrganizationName() {
        return organizationName;
    }

    public String getContactPhone() {
        return contactPhone;
    }

    public String getContactEmail() {
        return contactEmail;
    }

    public int getSessionHours() {
        return sessionHours;
    }

    public int getLoginMaxFailures() {
        return loginMaxFailures;
    }

    public int getLoginBlockMinutes() {
        return loginBlockMinutes;
    }

    public int getActivationLinkHours() {
        return activationLinkHours;
    }

    public int getPdfMaxMb() {
        return pdfMaxMb;
    }

    public boolean isMaintenanceEnabled() {
        return maintenanceEnabled;
    }

    public String getMaintenanceMessage() {
        return maintenanceMessage;
    }

    public UUID getUpdatedBy() {
        return updatedBy;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Long getVersion() {
        return version;
    }
}
