package com.fivebros.backend.operating;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.account.UserAccountRepository;
import com.fivebros.backend.audit.AuditCodes.Action;
import com.fivebros.backend.audit.AuditCodes.Entity;
import com.fivebros.backend.audit.AuditService;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.operating.dto.OperatingConfigResponse;
import com.fivebros.backend.operating.dto.OperatingConfigResponse.Version;
import com.fivebros.backend.operating.dto.OperatingValues;
import com.fivebros.backend.operating.dto.UpdateOperatingConfigRequest;

@Service
@Transactional(readOnly = true)
public class OperatingConfigService {

    /** Ba số không có cột riêng, lưu trong operating_parameters. */
    private record Parameters(
            BigDecimal energyReservePercent, BigDecimal chargeRatePercentPerMinute, BigDecimal chargeTargetPercent) {}

    private final OperatingConfigRepository configs;
    private final UserAccountRepository users;
    private final AuditService audit;
    private final ObjectMapper json;
    private final Clock clock;

    public OperatingConfigService(
            OperatingConfigRepository configs,
            UserAccountRepository users,
            AuditService audit,
            ObjectMapper json,
            Clock clock) {
        this.configs = configs;
        this.users = users;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    public OperatingConfigResponse get() {
        List<OperatingConfigVersion> latest = configs.findTop50ByOrderByVersionNoDesc();
        Map<UUID, String> names =
                users
                        .findAllById(latest.stream()
                                .map(version -> version.createdBy)
                                .distinct()
                                .toList())
                        .stream()
                        .collect(Collectors.toMap(UserAccount::getId, UserAccount::getFullName));
        List<Version> versions = latest.stream()
                .map(version -> new Version(
                        version.id,
                        version.versionNo,
                        values(version),
                        version.reason,
                        names.get(version.createdBy),
                        version.activatedAt,
                        version.retiredAt))
                .toList();
        Version current = versions.stream()
                .filter(version -> version.activatedAt() != null && version.retiredAt() == null)
                .findFirst()
                .orElse(null);
        return new OperatingConfigResponse(current, versions);
    }

    /** Lưu là áp dụng ngay. Hai người lưu cùng lúc thì version_no UNIQUE chặn người sau. */
    @Transactional
    public OperatingConfigResponse update(UUID actor, UpdateOperatingConfigRequest request) {
        OperatingConfigVersion current = configs.findFirstByActivatedAtIsNotNullAndRetiredAtIsNullOrderByVersionNoDesc()
                .orElse(null);
        if (request.baseVersionNo() != (current == null ? 0 : current.versionNo)) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "Data has changed; reload before updating");
        }
        Instant now = clock.instant();
        OperatingValues values = request.values();
        if (current != null) current.retiredAt = now;
        int number = configs.findFirstByOrderByVersionNoDesc()
                        .map(version -> version.versionNo)
                        .orElse(0)
                + 1;
        OperatingConfigVersion next = new OperatingConfigVersion(number, actor, now);
        next.weatherTtlMinutes = values.weatherTtlMinutes();
        next.socTtlMinutes = values.socTtlMinutes();
        next.sohMaxAgeDays = values.sohMaxAgeDays();
        next.operatingParameters = json.writeValueAsString(new Parameters(
                values.energyReservePercent(), values.chargeRatePercentPerMinute(), values.chargeTargetPercent()));
        next.reason = request.reason().strip();
        configs.saveAndFlush(next);
        audit.record(
                actor,
                Entity.OPERATING_CONFIG,
                "v" + number,
                current == null ? Action.CREATE : Action.UPDATE,
                current == null ? null : values(current),
                values,
                next.reason);
        return get();
    }

    private OperatingValues values(OperatingConfigVersion version) {
        Parameters parameters = json.readValue(version.operatingParameters, Parameters.class);
        return new OperatingValues(
                version.weatherTtlMinutes,
                version.socTtlMinutes,
                version.sohMaxAgeDays,
                parameters.energyReservePercent(),
                parameters.chargeRatePercentPerMinute(),
                parameters.chargeTargetPercent());
    }
}
