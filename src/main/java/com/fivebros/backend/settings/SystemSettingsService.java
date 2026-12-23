package com.fivebros.backend.settings;

import java.time.Clock;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.account.UserAccountRepository;
import com.fivebros.backend.audit.AuditCodes.Action;
import com.fivebros.backend.audit.AuditCodes.Entity;
import com.fivebros.backend.audit.AuditService;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.settings.dto.PublicSettingsResponse;
import com.fivebros.backend.settings.dto.SystemSettingsResponse;
import com.fivebros.backend.settings.dto.UpdateSystemSettingsRequest;

/** Đọc thẳng database mỗi lần cần, không cache, nên lưu xong là có hiệu lực ngay trên mọi instance. */
@Service
@Transactional(readOnly = true)
public class SystemSettingsService {

    private static final String AUDIT_KEY = "system";

    private final SystemSettingsRepository settings;
    private final UserAccountRepository users;
    private final AuditService audit;
    private final Clock clock;

    public SystemSettingsService(
            SystemSettingsRepository settings, UserAccountRepository users, AuditService audit, Clock clock) {
        this.settings = settings;
        this.users = users;
        this.audit = audit;
        this.clock = clock;
    }

    /** Cấu hình đang áp dụng, dùng cho các module khác. */
    public SystemSettings current() {
        return settings.findById(SystemSettings.ID)
                .orElseThrow(() -> new IllegalStateException("system_settings has no row"));
    }

    public SystemSettingsResponse get() {
        return describe(current());
    }

    public PublicSettingsResponse getPublic() {
        return PublicSettingsResponse.from(current());
    }

    @Transactional
    public SystemSettingsResponse update(UUID actor, UpdateSystemSettingsRequest request) {
        SystemSettings current = current();
        if (!request.version().equals(current.getVersion())) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "Data has changed; reload before updating");
        }
        if (request.maintenanceEnabled()
                && (request.maintenanceMessage() == null
                        || request.maintenanceMessage().isBlank())) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "MAINTENANCE_MESSAGE_REQUIRED",
                    "Enter the message to show while maintenance is on");
        }
        Object before = snapshot(describe(current));
        current.update(request, actor, clock.instant());
        settings.flush();
        SystemSettingsResponse after = describe(current);
        audit.record(
                actor,
                Entity.SYSTEM_SETTING,
                AUDIT_KEY,
                Action.UPDATE,
                before,
                snapshot(after),
                request.reason().strip());
        return after;
    }

    private SystemSettingsResponse describe(SystemSettings current) {
        String name = current.getUpdatedBy() == null
                ? null
                : users.findById(current.getUpdatedBy())
                        .map(UserAccount::getFullName)
                        .orElse(null);
        return SystemSettingsResponse.from(current, name);
    }

    private Object snapshot(SystemSettingsResponse response) {
        return audit.pick(
                response,
                "organizationName",
                "contactPhone",
                "contactEmail",
                "sessionHours",
                "loginMaxFailures",
                "loginBlockMinutes",
                "activationLinkHours",
                "pdfMaxMb",
                "maintenanceEnabled",
                "maintenanceMessage");
    }
}
