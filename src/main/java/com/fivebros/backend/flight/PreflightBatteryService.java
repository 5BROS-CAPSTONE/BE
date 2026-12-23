package com.fivebros.backend.flight;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.audit.AuditCodes.Action;
import com.fivebros.backend.audit.AuditCodes.Entity;
import com.fivebros.backend.audit.AuditService;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.fleet.BatterySohService;
import com.fivebros.backend.flight.PreflightBatteryRepository.Installed;
import com.fivebros.backend.flight.PreflightBatteryRepository.Plan;
import com.fivebros.backend.flight.PreflightBatteryRepository.StoredSoc;
import com.fivebros.backend.flight.dto.PreflightBatteryDtos.*;

@Service
@Transactional(readOnly = true)
class PreflightBatteryService {
    private static final Set<String> PRE_FLIGHT = Set.of("PLANNED", "ASSESSED", "APPROVED");

    private final PreflightBatteryRepository data;
    private final BatterySohService sohService;
    private final AuditService audit;
    private final Clock clock;

    PreflightBatteryService(
            PreflightBatteryRepository data, BatterySohService sohService, AuditService audit, Clock clock) {
        this.data = data;
        this.sohService = sohService;
        this.audit = audit;
        this.clock = clock;
    }

    PreflightBattery get(UUID record, UUID actor) {
        Plan plan = plan(record, actor);
        return view(plan, data.installed(plan), data.latestCheck(plan).orElse(null), clock.instant());
    }

    @Transactional
    PreflightBattery save(UUID record, UUID actor, SaveSoc request) {
        Plan original = plan(record, actor);
        // Same lock order as battery replacement and DC.1: lock the drone before the flight record.
        if (!data.lockDrone(original.drone()) || !data.lockRecord(record)) {
            throw conflict("PREFLIGHT_PLAN_CHANGED", "Reload the current flight plan");
        }
        Plan plan = plan(record, actor);
        if (!plan.drone().equals(original.drone()) || !request.planVersion().equals(plan.version())) {
            throw conflict("PREFLIGHT_PLAN_CHANGED", "Reload the current flight plan");
        }
        List<Installed> installed = data.installed(plan);
        var issues = installationIssues(plan, installed);
        if (!issues.isEmpty())
            throw conflict(issues.getFirst(), "Recheck the planned drone and its installed batteries");
        Map<UUID, SocInput> inputs = new HashMap<>();
        for (SocInput input : request.batteries()) {
            if (inputs.putIfAbsent(input.batteryId(), input) != null) {
                throw badRequest("PREFLIGHT_DUPLICATE_BATTERY", "Submit one SoC reading per battery");
            }
        }
        if (!inputs.keySet().equals(installed.stream().map(Installed::id).collect(Collectors.toSet()))) {
            throw badRequest("PREFLIGHT_BATTERY_SET_MISMATCH", "Submit SoC for every installed battery in the plan");
        }
        Instant now = clock.instant();
        Integer ttl = data.socTtl(now);
        if (ttl == null || ttl <= 0) {
            throw conflict("PREFLIGHT_SOC_CONFIG_MISSING", "No active SoC freshness configuration is available");
        }
        Instant validUntil = request.batteries().stream()
                .map(input -> {
                    if (input.measuredAt().isAfter(now)) {
                        throw badRequest("PREFLIGHT_SOC_IN_FUTURE", "The measurement timestamp is in the future");
                    }
                    if (!input.measuredAt().isAfter(now.minus(ttl, ChronoUnit.MINUTES))) {
                        throw conflict("PREFLIGHT_SOC_EXPIRED", "Measure the battery again before submitting SoC");
                    }
                    return input.measuredAt().plus(ttl, ChronoUnit.MINUTES);
                })
                .min(Instant::compareTo)
                .orElseThrow();

        UUID check = data.insertDraftCheck(plan, now, validUntil);
        for (Installed battery : installed) {
            UUID soc = data.insertSoc(plan, inputs.get(battery.id()), now);
            var soh = sohService.effectiveSoh(battery.id(), now).orElse(null);
            if (soh == null || soh.expired() == null) {
                data.link(
                        plan,
                        check,
                        battery.id(),
                        soc,
                        soh == null ? null : soh.reading().id(),
                        "MISSING_DATA",
                        soh == null ? "SOH_MISSING" : "SOH_CONFIG_MISSING");
            } else {
                data.link(
                        plan,
                        check,
                        battery.id(),
                        soc,
                        soh.reading().id(),
                        soh.expired() ? "FAIL" : "PASS",
                        soh.expired() ? "SOH_EXPIRED" : null);
            }
        }
        PreflightBattery result = view(plan, installed, check, now);
        audit.recordForTicket(
                plan.ticket(),
                actor,
                Entity.FLIGHT_RECORD,
                record,
                Action.RECORD_PREFLIGHT_SOC,
                null,
                Map.of("preflightCheckId", check, "planVersion", plan.version(), "batteries", request.batteries()),
                null);
        return result;
    }

    private Plan plan(UUID id, UUID actor) {
        Plan plan = data.currentPlan(id)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "FLIGHT_RECORD_NOT_FOUND", "The flight record was not found"));
        if (plan.operator() == null || !plan.operator().equals(actor)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "PREFLIGHT_OPERATOR_REQUIRED",
                    "Only the assigned operator may check batteries");
        }
        if (!PRE_FLIGHT.contains(plan.recordStatus())) {
            throw conflict("PREFLIGHT_RECORD_CLOSED", "The flight record is no longer in preflight");
        }
        return plan;
    }

    private PreflightBattery view(Plan plan, List<Installed> installed, UUID check, Instant now) {
        Map<UUID, StoredSoc> saved = check == null
                ? Map.of()
                : data.readings(check).stream().collect(Collectors.toMap(StoredSoc::battery, row -> row));
        Integer ttl = data.socTtl(now);
        var issues = installationIssues(plan, installed);
        List<BatteryInput> batteries = installed.stream()
                .map(battery -> {
                    StoredSoc value = battery.reserved() ? saved.get(battery.id()) : null;
                    SocReading reading = value == null
                            ? null
                            : new SocReading(
                                    value.reading(),
                                    value.percent(),
                                    value.measuredAt(),
                                    value.source(),
                                    ttl == null || ttl <= 0
                                            ? null
                                            : value.measuredAt().plus(ttl, ChronoUnit.MINUTES));
                    return new BatteryInput(battery.id(), battery.serial(), battery.slot(), reading);
                })
                .toList();
        if (ttl == null || ttl <= 0) issues.add("PREFLIGHT_SOC_CONFIG_MISSING");
        if (batteries.stream().anyMatch(battery -> battery.soc() == null)) issues.add("PREFLIGHT_SOC_MISSING");
        if (batteries.stream()
                .map(BatteryInput::soc)
                .anyMatch(soc -> soc != null
                        && soc.validUntil() != null
                        && !soc.validUntil().isAfter(now))) {
            issues.add("PREFLIGHT_SOC_EXPIRED");
        }
        return new PreflightBattery(
                plan.record(),
                plan.ticket(),
                plan.attempt(),
                plan.version(),
                plan.drone(),
                plan.droneName(),
                check,
                batteries,
                issues);
    }

    private ArrayList<String> installationIssues(Plan plan, List<Installed> installed) {
        var issues = new ArrayList<String>();
        if (!"AVAILABLE".equals(plan.droneStatus())) issues.add("PREFLIGHT_DRONE_UNAVAILABLE");
        Integer count = plan.batteryCount();
        if (count == null
                || count <= 0
                || installed.size() != count
                || installed.stream().anyMatch(battery -> !battery.compatible() || battery.slot() > count)) {
            issues.add("PREFLIGHT_BATTERIES_INCOMPLETE");
        }
        if (installed.stream().anyMatch(battery -> !battery.reserved())) issues.add("PREFLIGHT_BATTERY_PLAN_CHANGED");
        return issues;
    }

    private static ApiException conflict(String code, String text) {
        return new ApiException(HttpStatus.CONFLICT, code, text);
    }

    private static ApiException badRequest(String code, String text) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, text);
    }
}
