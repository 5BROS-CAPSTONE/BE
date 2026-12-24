package com.fivebros.backend.fleet;

import static com.fivebros.backend.fleet.BatterySohService.BUSINESS_ZONE;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.hibernate.Hibernate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.audit.AuditCodes;
import com.fivebros.backend.audit.AuditService;
import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.fleet.dto.BatteryDtos.*;
import com.fivebros.backend.fleet.dto.FleetLifecycleDtos.InstalledBattery;
import com.fivebros.backend.planning.FleetPlanImpact;

@Service
@Transactional(readOnly = true)
class BatteryService {
    private final BatteryRepository batteries;
    private final BatteryRecords records;
    private final DroneRepository drones;
    private final UavProfileRepository profiles;
    private final FleetLifecycleRepository fleetRecords;
    private final FleetPlanImpact planImpact;
    private final AuditService audit;
    private final Clock clock;

    BatteryService(
            BatteryRepository batteries,
            BatteryRecords records,
            DroneRepository drones,
            UavProfileRepository profiles,
            FleetLifecycleRepository fleetRecords,
            FleetPlanImpact planImpact,
            AuditService audit,
            Clock clock) {
        this.batteries = batteries;
        this.records = records;
        this.drones = drones;
        this.profiles = profiles;
        this.fleetRecords = fleetRecords;
        this.planImpact = planImpact;
        this.audit = audit;
        this.clock = clock;
    }

    PageResponse<BatterySummary> list(String search, Status status, UUID uavProfileId, int page, int size) {
        return records.list(search, status, uavProfileId, page, size, records.sohAge(clock.instant(), BUSINESS_ZONE));
    }

    BatteryDetails get(UUID id) {
        return new BatteryDetails(summary(id), records.sohHistory(id), records.installationHistory(id));
    }

    @Transactional
    BatterySummary create(UUID actor, CreateBattery request) {
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, BUSINESS_ZONE);
        LocalDate firstUsedOn = request.firstUsedOn() == null ? today : request.firstUsedOn();
        if (request.measuredOn().isAfter(today) || firstUsedOn.isAfter(today)) {
            throw badRequest("BATTERY_DATE_IN_FUTURE", "Battery dates must not be in the future");
        }
        String serial = request.serial().strip();
        if (batteries.existsBySerialNumber(serial)) throw duplicateSerial();
        UavProfile profile = activeProfile(request.uavProfileId());
        Battery battery = batteries.saveAndFlush(
                new Battery(actor, now, serial, request.nominalCapacityAh(), profile, firstUsedOn));
        records.saveInitialSoh(
                battery.id,
                request.initialSohPercent(),
                request.measuredOn().atStartOfDay(BUSINESS_ZONE).toInstant(),
                actor,
                now);
        BatterySummary after = summary(battery.id);
        audit.record(actor, AuditCodes.Entity.BATTERY, battery.id, AuditCodes.Action.CREATE, null, after, null);
        return after;
    }

    @Transactional
    BatterySummary update(UUID actor, UUID id, UpdateBattery request) {
        // Fleet operations lock the drone before its batteries. Recheck the installation after acquiring both locks.
        UUID attachedDrone = attachedDrone(id);
        Drone drone = attachedDrone == null ? null : lockedDrone(attachedDrone);
        Battery battery = lockedBattery(id, request.version());
        if (!Objects.equals(attachedDrone, attachedDrone(id))) {
            throw conflict("BATTERY_ASSIGNMENT_CHANGED", "Reload the battery installation and retry");
        }
        if (drone != null && drone.status == DroneStatus.IN_MISSION) {
            throw conflict("DRONE_IN_MISSION", "Battery details cannot change during a flight");
        }
        boolean profileChanged = !profileId(battery).equals(request.uavProfileId());
        if (profileChanged && drone != null) {
            throw conflict("BATTERY_INSTALLED", "Detach the battery before changing its UAV Profile");
        }
        String serial = request.serial().strip();
        if (batteries.existsBySerialNumberAndIdNot(serial, id)) throw duplicateSerial();
        boolean capacityChanged = battery.nominalCapacityAh.compareTo(request.nominalCapacityAh()) != 0;
        BatterySummary before = summary(id);
        Instant now = clock.instant();
        if (profileChanged) battery.uavProfile = activeProfile(request.uavProfileId());
        battery.serialNumber = serial;
        battery.nominalCapacityAh = request.nominalCapacityAh();
        battery.touch(actor, now);
        batteries.flush();

        if (capacityChanged && drone != null) {
            planImpact.invalidate(drone.id, false, false, "BATTERY_CAPACITY_CHANGED", actor, now);
        }
        BatterySummary after = summary(id);
        audit.record(actor, AuditCodes.Entity.BATTERY, id, AuditCodes.Action.UPDATE, before, after, null);
        return after;
    }

    @Transactional
    BatterySummary retire(UUID actor, UUID id, RetireBattery request) {
        Battery battery = lockedBattery(id, request.version());
        if (attachedDrone(id) != null) {
            throw conflict("BATTERY_INSTALLED", "Detach the battery before retiring it");
        }
        BatterySummary before = summary(id);
        Instant now = clock.instant();
        battery.deactivatedAt = now;
        battery.deactivatedBy = actor;
        battery.touch(actor, now);
        batteries.flush();
        BatterySummary after = summary(id);
        audit.record(actor, AuditCodes.Entity.BATTERY, id, AuditCodes.Action.UPDATE, before, after, null);
        return after;
    }

    BatterySet getBatterySet(UUID droneId) {
        Drone drone = drones.findById(droneId).orElseThrow(BatteryService::missingDrone);
        return batterySet(drone);
    }

    @Transactional
    BatterySet install(UUID actor, UUID droneId, InstallBatteries request) {
        Drone drone = lockedDrone(droneId);
        requireUnavailable(drone);
        int required = FleetLifecycleService.requiredBatteries(drone);
        List<InstalledBattery> installed = fleetRecords.installedBatteries(droneId);
        var assignments = request.assignments();
        if (assignments.size() > required - installed.size()) {
            throw conflict("BATTERY_SET_FULL", "The requested batteries exceed the capacity of the UAV Profile");
        }
        var occupiedSlots = new HashSet<Integer>();
        installed.forEach(battery -> occupiedSlots.add(battery.slot()));
        var incomingBatteries = new HashSet<UUID>();
        for (SlotAssignment assignment : assignments) {
            if (assignment.slot() > required) {
                throw badRequest("INVALID_BATTERY_SLOT", "The requested slot is outside the UAV Profile capacity");
            }
            if (!occupiedSlots.add(assignment.slot())) {
                throw conflict("BATTERY_SLOT_OCCUPIED", "A requested slot is occupied or repeated");
            }
            if (!incomingBatteries.add(assignment.batteryId())) {
                throw badRequest("DUPLICATE_BATTERY", "Each battery may only be assigned once per request");
            }
        }
        UUID droneProfile = Hibernate.unproxy(drone.uavProfile, UavProfile.class).id;
        // Requests may target several batteries installed on different drones, so acquire battery locks in UUID order.
        incomingBatteries.stream().sorted().forEach(id -> requireAssignable(id, droneProfile));
        Instant now = clock.instant();
        assignments.forEach(a -> records.install(droneId, a.batteryId(), a.slot(), actor, now, null));
        BatterySet after = batterySet(drone);
        audit.record(
                actor,
                AuditCodes.Entity.DRONE,
                droneId,
                AuditCodes.Action.BATTERY_INSTALL,
                new BatterySet(droneId, required, installed),
                after,
                null);
        return after;
    }

    @Transactional
    BatterySet replace(UUID actor, UUID droneId, UUID existingBatteryId, ReplaceBattery request) {
        Drone drone = lockedDrone(droneId);
        if (drone.status != DroneStatus.AVAILABLE && drone.status != DroneStatus.UNAVAILABLE) {
            throw conflict(
                    "DRONE_STATUS_BLOCKS_BATTERY_CHANGES", "A drone in flight or retired cannot replace batteries");
        }
        Installation previous = installationOnDrone(droneId, existingBatteryId);
        requireAssignable(request.batteryId(), Hibernate.unproxy(drone.uavProfile, UavProfile.class).id);
        BatterySet before = batterySet(drone);
        String reason = UavProfile.clean(request.reason());
        Instant now = clock.instant();
        records.detach(previous.id(), actor, now, reason);
        records.install(droneId, request.batteryId(), previous.slot(), actor, now, reason);
        planImpact.invalidate(droneId, false, false, "BATTERY_REPLACED", actor, now);
        BatterySet after = batterySet(drone);
        audit.record(actor, AuditCodes.Entity.DRONE, droneId, AuditCodes.Action.BATTERY_REPLACE, before, after, reason);
        return after;
    }

    @Transactional
    BatterySet detach(UUID actor, UUID droneId, UUID batteryId, String reason) {
        Drone drone = lockedDrone(droneId);
        requireUnavailable(drone);
        Installation installation = installationOnDrone(droneId, batteryId);
        BatterySet before = batterySet(drone);
        String cleanReason = UavProfile.clean(reason);
        records.detach(installation.id(), actor, clock.instant(), cleanReason);
        BatterySet after = batterySet(drone);
        audit.record(
                actor, AuditCodes.Entity.DRONE, droneId, AuditCodes.Action.BATTERY_DETACH, before, after, cleanReason);
        return after;
    }

    private BatterySet batterySet(Drone drone) {
        return new BatterySet(
                drone.id, FleetLifecycleService.requiredBatteries(drone), fleetRecords.installedBatteries(drone.id));
    }

    private BatterySummary summary(UUID id) {
        return records.get(id, records.sohAge(clock.instant(), BUSINESS_ZONE))
                .orElseThrow(BatteryService::missingBattery);
    }

    private UUID attachedDrone(UUID id) {
        return records.activeInstallation(id).map(Installation::droneId).orElse(null);
    }

    private Drone lockedDrone(UUID id) {
        return drones.findForUpdate(id).orElseThrow(BatteryService::missingDrone);
    }

    private Battery lockedBattery(UUID id, Long version) {
        Battery battery = batteries.findForUpdate(id).orElseThrow(BatteryService::missingBattery);
        FleetService.checkVersion(battery, version);
        if (battery.deactivatedAt != null) throw retiredBattery();
        if (battery.createdBy == null || battery.createdAt == null || battery.firstUsedOn == null) {
            throw conflict("BATTERY_REGISTRATION_INCOMPLETE", "Legacy battery registration data is incomplete");
        }
        return battery;
    }

    private UavProfile activeProfile(UUID id) {
        UavProfile profile = profiles.findForUpdate(id)
                .orElseThrow(() ->
                        new ApiException(HttpStatus.NOT_FOUND, "UAV_PROFILE_NOT_FOUND", "UAV Profile was not found"));
        if (profile.deactivatedAt != null) throw conflict("UAV_PROFILE_RETIRED", "The UAV Profile is retired");
        return profile;
    }

    private void requireAssignable(UUID id, UUID droneProfile) {
        Battery battery = batteries.findForUpdate(id).orElseThrow(BatteryService::missingBattery);
        if (battery.deactivatedAt != null) throw retiredBattery();
        if (!droneProfile.equals(profileId(battery))) {
            throw conflict("BATTERY_PROFILE_MISMATCH", "The battery and drone must use the same UAV Profile");
        }
        if (attachedDrone(id) != null) {
            throw conflict("BATTERY_INSTALLED", "The battery already belongs to an installed set");
        }
    }

    private UUID profileId(Battery battery) {
        return Hibernate.unproxy(battery.uavProfile, UavProfile.class).id;
    }

    private void requireUnavailable(Drone drone) {
        if (drone.status != DroneStatus.UNAVAILABLE) {
            throw conflict(
                    "DRONE_MUST_BE_UNAVAILABLE",
                    "Set the drone to Unavailable before installing or detaching batteries");
        }
    }

    private Installation installationOnDrone(UUID drone, UUID battery) {
        return records.activeInstallation(battery)
                .filter(i -> i.droneId().equals(drone))
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "BATTERY_INSTALLATION_NOT_FOUND",
                        "The selected battery is not installed on this drone"));
    }

    private static ApiException badRequest(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }

    private static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    private static ApiException duplicateSerial() {
        return conflict("BATTERY_SERIAL_EXISTS", "A battery with this serial already exists");
    }

    private static ApiException retiredBattery() {
        return conflict("BATTERY_RETIRED", "The battery is retired");
    }

    private static ApiException missingBattery() {
        return new ApiException(HttpStatus.NOT_FOUND, "BATTERY_NOT_FOUND", "Battery was not found");
    }

    private static ApiException missingDrone() {
        return new ApiException(HttpStatus.NOT_FOUND, "DRONE_NOT_FOUND", "Drone was not found");
    }
}
