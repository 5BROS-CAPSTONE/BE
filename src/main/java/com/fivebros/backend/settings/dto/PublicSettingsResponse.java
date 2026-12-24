package com.fivebros.backend.settings.dto;

import com.fivebros.backend.settings.SystemSettings;

/** Phần ai cũng xem được, kể cả khi chưa đăng nhập. Không đưa các con số bảo mật vào đây. */
public record PublicSettingsResponse(
        String organizationName, String contactPhone, String contactEmail, String maintenanceMessage) {

    /** maintenanceMessage là null khi không bật bảo trì, để không lộ nội dung đang soạn sẵn. */
    public static PublicSettingsResponse from(SystemSettings settings) {
        return new PublicSettingsResponse(
                settings.getOrganizationName(),
                settings.getContactPhone(),
                settings.getContactEmail(),
                settings.isMaintenanceEnabled() ? settings.getMaintenanceMessage() : null);
    }
}
