package com.fivebros.backend.settings.dto;

import java.time.Instant;

import com.fivebros.backend.settings.SystemSettings;

public record SystemSettingsResponse(
        String organizationName,
        String contactPhone,
        String contactEmail,
        int sessionHours,
        int loginMaxFailures,
        int loginBlockMinutes,
        int activationLinkHours,
        int pdfMaxMb,
        boolean maintenanceEnabled,
        String maintenanceMessage,
        /** null khi chưa ai sửa, vẫn là giá trị ban đầu. */
        String updatedByName,
        Instant updatedAt,
        Long version) {

    public static SystemSettingsResponse from(SystemSettings settings, String updatedByName) {
        return new SystemSettingsResponse(
                settings.getOrganizationName(),
                settings.getContactPhone(),
                settings.getContactEmail(),
                settings.getSessionHours(),
                settings.getLoginMaxFailures(),
                settings.getLoginBlockMinutes(),
                settings.getActivationLinkHours(),
                settings.getPdfMaxMb(),
                settings.isMaintenanceEnabled(),
                settings.getMaintenanceMessage(),
                updatedByName,
                settings.getUpdatedAt(),
                settings.getVersion());
    }
}
