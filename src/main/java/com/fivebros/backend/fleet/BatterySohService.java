package com.fivebros.backend.fleet;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.audit.AuditCodes.Action;
import com.fivebros.backend.audit.AuditCodes.Entity;
import com.fivebros.backend.audit.AuditService;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.fleet.dto.BatteryDtos.RecordSoh;
import com.fivebros.backend.fleet.dto.BatteryDtos.SohImportError;
import com.fivebros.backend.fleet.dto.BatteryDtos.SohImportResult;
import com.fivebros.backend.fleet.dto.BatteryDtos.SohReading;
import com.fivebros.backend.fleet.dto.BatteryDtos.SohUpdate;
import com.fivebros.backend.planning.FleetPlanImpact;

@Service
@Transactional(readOnly = true)
public class BatterySohService {
    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter LOCAL_DATE =
            DateTimeFormatter.ofPattern("d/M/uuuu").withResolverStyle(ResolverStyle.STRICT);

    private final BatteryRepository batteries;
    private final BatteryRecords records;
    private final DroneRepository drones;
    private final FleetPlanImpact impact;
    private final AuditService audit;
    private final BatterySohFiles files;
    private final Clock clock;

    BatterySohService(
            BatteryRepository batteries,
            BatteryRecords records,
            DroneRepository drones,
            FleetPlanImpact impact,
            AuditService audit,
            BatterySohFiles files,
            Clock clock) {
        this.batteries = batteries;
        this.records = records;
        this.drones = drones;
        this.impact = impact;
        this.audit = audit;
        this.files = files;
        this.clock = clock;
    }

    public record EffectiveSoh(SohReading reading, Boolean expired) {}

    public Optional<EffectiveSoh> effectiveSoh(UUID battery, Instant at) {
        return records.latestSoh(battery, at)
                .map(reading -> new EffectiveSoh(
                        reading, records.sohAge(at, BUSINESS_ZONE).expired(reading.measuredAt())));
    }

    List<SohReading> history(UUID battery) {
        if (!batteries.existsById(battery)) throw missingBattery();
        return records.sohHistory(battery);
    }

    @Transactional
    SohUpdate record(UUID actor, UUID id, RecordSoh request) {
        Instant now = clock.instant();
        String error = measurementError(request.percent(), request.measuredOn(), now);
        if (error != null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, error, "Invalid SoH percentage or measurement date");
        }
        LockedBattery battery = lockForReadings(List.of(id)).get(id);
        if (battery.value().deactivatedAt != null) {
            throw new ApiException(HttpStatus.CONFLICT, "BATTERY_RETIRED", "The battery is retired");
        }
        SohReading before = records.latestSoh(id, now).orElse(null);
        SohReading saved = records.saveSoh(
                id, request.percent(), startOfDay(request.measuredOn()), actor, now, "MANUAL", null, null);
        boolean changed = changed(before, records.latestSoh(id, now).orElseThrow());
        if (changed && battery.droneId() != null) invalidate(battery.droneId(), actor, now);
        SohUpdate result = new SohUpdate(saved, changed);
        audit.record(actor, Entity.BATTERY, id, Action.RECORD_SOH, before, result, null);
        return result;
    }

    @Transactional
    SohImportResult importReadings(UUID actor, BatterySohImportFile file) {
        Instant now = clock.instant();
        List<String> serials = file.rows().stream()
                .filter(r -> r.error() == null)
                .map(r -> r.serial().strip())
                .filter(s -> !s.isEmpty())
                .distinct()
                .toList();
        Map<String, UUID> bySerial = new HashMap<>();
        if (!serials.isEmpty()) {
            batteries.findSerials(serials).forEach(battery -> bySerial.put(battery.getSerial(), battery.getId()));
        }
        Map<UUID, LockedBattery> locked = lockForReadings(bySerial.values());
        var errors = new ArrayList<SohImportError>();
        var measurements = new ArrayList<ImportedReading>();
        for (var row : file.rows()) {
            String serial = row.serial().strip();
            LockedBattery battery = locked.get(bySerial.get(serial));
            BigDecimal percent = parsePercent(row.percent());
            LocalDate date = parseDate(row.measuredOn());
            String error = row.error();
            if (error == null) {
                if (serial.isBlank()) {
                    error = "BATTERY_SERIAL_REQUIRED";
                } else if (battery == null || !serial.equals(battery.value().serialNumber)) {
                    error = "BATTERY_NOT_FOUND";
                } else if (battery.value().deactivatedAt != null) {
                    error = "BATTERY_RETIRED";
                } else {
                    error = measurementError(percent, date, now);
                }
            }
            if (error == null) {
                measurements.add(new ImportedReading(row.number(), battery.value().id, percent, date));
            } else {
                errors.add(new SohImportError(row.number(), serial, error));
            }
        }
        if (!errors.isEmpty()) return new SohImportResult(null, file.rows().size(), 0, errors);

        UUID batch = UUID.randomUUID();
        records.saveImportBatch(batch, files.keep(batch, file), actor, now, measurements.size());
        var before = new HashMap<UUID, Optional<SohReading>>();
        for (ImportedReading row : measurements) {
            before.computeIfAbsent(row.battery(), id -> records.latestSoh(id, now));
            records.saveSoh(
                    row.battery(),
                    row.percent(),
                    startOfDay(row.measuredOn()),
                    actor,
                    now,
                    "FILE_IMPORT",
                    batch,
                    row.number());
        }
        var affectedDrones = new TreeSet<UUID>();
        before.forEach((battery, previous) -> {
            UUID drone = locked.get(battery).droneId();
            if (drone != null
                    && changed(
                            previous.orElse(null),
                            records.latestSoh(battery, now).orElseThrow())) {
                affectedDrones.add(drone);
            }
        });
        affectedDrones.forEach(drone -> invalidate(drone, actor, now));
        SohImportResult result = new SohImportResult(batch, measurements.size(), measurements.size(), List.of());
        audit.record(actor, Entity.BATTERY_IMPORT, batch, Action.IMPORT_SOH, null, result, null);
        return result;
    }

    BatterySohFiles.Download importedFile(UUID batch) {
        return records.importFile(batch).map(files::open).orElseThrow(BatterySohFiles::missing);
    }

    private Map<UUID, LockedBattery> lockForReadings(Collection<UUID> ids) {
        var attachments = new HashMap<UUID, UUID>();
        var droneIds = new TreeSet<UUID>();
        for (UUID id : ids) {
            UUID drone = attachedDrone(id);
            attachments.put(id, drone);
            if (drone != null) droneIds.add(drone);
        }
        // Fleet operations acquire drone locks before battery locks, then DC.1 locks flight records.
        droneIds.forEach(id -> drones.findForUpdate(id).orElseThrow());
        var locked = new HashMap<UUID, LockedBattery>();
        for (UUID id : new TreeSet<>(ids)) {
            Battery battery = batteries.findForUpdate(id).orElseThrow(BatterySohService::missingBattery);
            UUID drone = attachments.get(id);
            if (!Objects.equals(drone, attachedDrone(id))) {
                throw new ApiException(
                        HttpStatus.CONFLICT, "BATTERY_ASSIGNMENT_CHANGED", "Reload the battery installation and retry");
            }
            locked.put(id, new LockedBattery(battery, drone));
        }
        return locked;
    }

    private UUID attachedDrone(UUID battery) {
        return records.activeInstallation(battery).map(row -> row.droneId()).orElse(null);
    }

    private void invalidate(UUID drone, UUID actor, Instant now) {
        impact.invalidate(drone, false, false, "BATTERY_SOH_CHANGED", actor, now);
    }

    private static boolean changed(SohReading before, SohReading after) {
        return before == null
                || !before.measuredAt().equals(after.measuredAt())
                || before.percent().compareTo(after.percent()) != 0;
    }

    private static String measurementError(BigDecimal percent, LocalDate date, Instant now) {
        if (percent == null
                || percent.signum() < 0
                || percent.compareTo(BigDecimal.valueOf(100)) > 0
                || percent.stripTrailingZeros().scale() > 100) return "INVALID_SOH_PERCENT";
        if (date == null || date.getYear() < 1) return "INVALID_SOH_DATE";
        return date.isAfter(LocalDate.ofInstant(now, BUSINESS_ZONE)) ? "SOH_DATE_IN_FUTURE" : null;
    }

    private static BigDecimal parsePercent(String value) {
        String text = value.strip();
        if (text.endsWith("%")) text = text.substring(0, text.length() - 1).strip();
        if (text.length() > 100 || !text.matches("[0-9]+(?:[.,][0-9]+)?")) return null;
        return new BigDecimal(text.replace(',', '.'));
    }

    private static LocalDate parseDate(String value) {
        try {
            String text = value.strip();
            return text.contains("/") ? LocalDate.parse(text, LOCAL_DATE) : LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static Instant startOfDay(LocalDate date) {
        return date.atStartOfDay(BUSINESS_ZONE).toInstant();
    }

    private static ApiException missingBattery() {
        return new ApiException(HttpStatus.NOT_FOUND, "BATTERY_NOT_FOUND", "Battery was not found");
    }

    private record LockedBattery(Battery value, UUID droneId) {}

    private record ImportedReading(int number, UUID battery, BigDecimal percent, LocalDate measuredOn) {}
}
