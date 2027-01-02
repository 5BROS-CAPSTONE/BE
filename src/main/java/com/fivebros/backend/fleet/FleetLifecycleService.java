package com.fivebros.backend.fleet;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import jakarta.persistence.EntityManager;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.audit.AuditCodes.Action;
import com.fivebros.backend.audit.AuditCodes.Entity;
import com.fivebros.backend.audit.AuditService;
import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.fleet.dto.FleetLifecycleDtos.*;
import com.fivebros.backend.planning.FleetPlanImpact;
import com.fivebros.backend.planning.FleetPlanImpact.AssessmentImpact;

@Service
@Transactional(readOnly = true)
class FleetLifecycleService {
    private final DroneRepository drones;
    private final DroneMaintenanceRepository maintenance;
    private final FleetLifecycleRepository records;
    private final FleetPlanImpact impact;
    private final EntityManager entities;
    private final AuditService audit;
    private final Clock clock;

    FleetLifecycleService(
            DroneRepository drones,
            DroneMaintenanceRepository maintenance,
            FleetLifecycleRepository records,
            FleetPlanImpact impact,
            EntityManager entities,
            AuditService audit,
            Clock clock) {
        this.drones = drones;
        this.maintenance = maintenance;
        this.records = records;
        this.impact = impact;
        this.entities = entities;
        this.audit = audit;
        this.clock = clock;
    }

    DroneLifecycle lifecycle(UUID id) {
        Drone drone = drones.findById(id).orElseThrow(FleetLifecycleService::missingDrone);
        return new DroneLifecycle(
                drone.unavailableReasonCode,
                drone.unavailableReasonDetail,
                drone.statusChangedAt,
                requiredBatteries(drone),
                records.installedBatteries(id),
                records.history(id),
                records.informationHistory(id),
                records.reservations(id),
                hasOpenMaintenance(id));
    }

    DroneCounts counts() {
        var counts = new EnumMap<DroneStatus, Long>(DroneStatus.class);
        for (DroneStatus status : DroneStatus.values()) counts.put(status, drones.countByStatus(status));
        return new DroneCounts(counts);
    }

    List<AssessmentImpact> impact(UUID id) {
        if (!drones.existsById(id)) throw missingDrone();
        return impact.preview(id, false);
    }

    @Transactional
    DroneResponse makeUnavailable(UUID actor, UUID id, TransitionRequest request) {
        Drone drone = lockedDrone(id);
        FleetService.checkVersion(drone, request.version());
        requireStatus(drone, DroneStatus.AVAILABLE);
        String reason = UavProfile.clean(request.reason());
        if (reason == null) throw new ApiException(HttpStatus.BAD_REQUEST, "REASON_REQUIRED", "Enter a reason");
        Instant now = clock.instant();
        transition(drone, DroneStatus.UNAVAILABLE, "OTHER", reason, actor, now, null);
        impact.invalidate(id, false, true, "DRONE_UNAVAILABLE", actor, now);
        return response(drone);
    }

    @Transactional
    DroneResponse reopen(UUID actor, UUID id, TransitionRequest request) {
        Drone drone = lockedDrone(id);
        FleetService.checkVersion(drone, request.version());
        requireStatus(drone, DroneStatus.UNAVAILABLE);
        requireNoOpenMaintenance(id);
        if (!batteriesReady(drone, records.installedBatteries(id))) {
            throw conflict("DRONE_BATTERIES_INCOMPLETE", "The installed battery set does not meet the UAV Profile");
        }
        transition(drone, DroneStatus.AVAILABLE, "REOPENED", null, actor, clock.instant(), null);
        return response(drone);
    }

    @Transactional
    DroneResponse retire(UUID actor, UUID id, TransitionRequest request) {
        Drone drone = lockedDrone(id);
        FleetService.checkVersion(drone, request.version());
        requireMaintainable(drone);
        requireNoOpenMaintenance(id);
        Instant now = clock.instant();
        String reason = UavProfile.clean(request.reason());
        drone.retiredAt = now;
        drone.retiredBy = actor;
        drone.retirementReason = reason;
        transition(drone, DroneStatus.RETIRED, "RETIRED", reason, actor, now, null);
        impact.invalidate(id, false, true, "DRONE_RETIRED", actor, now);
        records.detachBatteries(id, actor, now);
        return response(drone);
    }

    PageResponse<MaintenanceResponse> maintenanceHistory(UUID id, int page, int size) {
        if (!drones.existsById(id)) throw missingDrone();
        var periods = maintenance.findAllByDroneId(
                id, PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "recordedAt", "id")));
        var names = records.actorNames(periods.stream().flatMap(p -> Stream.of(p.openedBy, p.closedBy)));
        return PageResponse.from(periods.map(period -> maintenanceResponse(period, names)));
    }

    MaintenanceResponse maintenanceDetails(UUID id, UUID period) {
        return maintenanceResponse(findMaintenance(id, period));
    }

    @Transactional
    MaintenanceResponse startMaintenance(UUID actor, UUID id, MaintenanceStart request) {
        Drone drone = lockedDrone(id);
        requireMaintainable(drone);
        requireNoOpenMaintenance(id);
        Instant now = clock.instant();
        var period = new DroneMaintenancePeriod();
        period.id = UUID.randomUUID();
        period.drone = drone;
        period.status = DroneMaintenancePeriod.Status.OPEN;
        period.workDescription = request.description().strip();
        period.openedBy = actor;
        period.startedAt = toInstant(request.startedOn());
        period.recordedAt = now;
        entities.persist(period);
        entities.flush();
        boolean wasAvailable = drone.status == DroneStatus.AVAILABLE;
        transition(drone, DroneStatus.UNAVAILABLE, "MAINTENANCE", null, actor, now, period.id);
        if (wasAvailable) {
            impact.invalidate(id, false, true, "MAINTENANCE_STARTED", actor, now);
        }
        MaintenanceResponse after = maintenanceResponse(period);
        audit.record(actor, Entity.DRONE, id, Action.MAINTENANCE_START, null, after, null);
        return after;
    }

    @Transactional
    MaintenanceResponse closeMaintenance(UUID actor, UUID id, UUID maintenanceId, MaintenanceClose request) {
        Drone drone = lockedDrone(id);
        DroneMaintenancePeriod period = findMaintenance(id, maintenanceId);
        if (period.status != DroneMaintenancePeriod.Status.OPEN) {
            throw conflict("MAINTENANCE_ALREADY_CLOSED", "The maintenance period is already closed");
        }
        requireStatus(drone, DroneStatus.UNAVAILABLE);
        if (request.endedOn().isAfter(LocalDate.now(clock))) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "INVALID_MAINTENANCE_DATES", "End date cannot be in the future");
        }
        Instant ended = toInstant(request.endedOn());
        if (request.endedOn().isBefore(toDate(period.startedAt))) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "INVALID_MAINTENANCE_DATES", "End date precedes the start date");
        }
        boolean completed = request.result() == MaintenanceResult.COMPLETED;
        String reason = UavProfile.clean(request.closeReason());
        if (!completed && reason == null) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CLOSE_REASON_REQUIRED", "Enter a reason for incomplete maintenance");
        }
        MaintenanceResponse before = maintenanceResponse(period);
        List<InstalledBattery> batteries = records.installedBatteries(id);
        Instant now = clock.instant();
        period.status = completed ? DroneMaintenancePeriod.Status.COMPLETED : DroneMaintenancePeriod.Status.INCOMPLETE;
        period.closedBy = actor;
        period.endedAt = ended;
        period.closedAt = now;
        period.maintenanceNotes = UavProfile.clean(request.notes());
        period.closeReason = completed ? null : reason;
        period.requiredBatteryCountAtClose = requiredBatteries(drone);
        period.installedBatteryCountAtClose = batteries.size();
        records.writeParts(period.id, request.parts());
        if (completed && batteriesReady(drone, batteries)) {
            transition(drone, DroneStatus.AVAILABLE, "MAINTENANCE_COMPLETED", null, actor, now, period.id);
        } else if ("MAINTENANCE".equals(drone.unavailableReasonCode)) {
            transition(
                    drone,
                    DroneStatus.UNAVAILABLE,
                    completed ? "NO_BATTERIES" : "OTHER",
                    completed ? null : reason,
                    actor,
                    now,
                    period.id);
        }
        MaintenanceResponse after = maintenanceResponse(period);
        audit.record(actor, Entity.DRONE, id, Action.MAINTENANCE_CLOSE, before, after, reason);
        return after;
    }

    private DroneResponse response(Drone drone) {
        drones.flush();
        return DroneResponse.from(
                drone,
                records.installedBatteries(drone.id).stream()
                        .map(InstalledBattery::id)
                        .toList(),
                records.reservations(drone.id));
    }

    private void transition(
            Drone drone, DroneStatus next, String code, String reason, UUID actor, Instant now, UUID maintenance) {
        DroneStatus previous = drone.status;
        drone.status = next;
        drone.statusChangedAt = now;
        drone.unavailableReasonCode = next == DroneStatus.UNAVAILABLE ? code : null;
        drone.unavailableReasonDetail = next == DroneStatus.UNAVAILABLE ? reason : null;
        drone.touch(actor, now);
        records.recordStatus(drone.id, previous.name(), next, code, reason, actor, now, maintenance);
        audit.record(
                actor,
                Entity.DRONE,
                drone.id,
                Action.DRONE_STATUS_CHANGE,
                Map.of("status", previous),
                Map.of("status", next, "reasonCode", code),
                reason);
    }

    private MaintenanceResponse maintenanceResponse(DroneMaintenancePeriod period) {
        return maintenanceResponse(period, records.actorNames(Stream.of(period.openedBy, period.closedBy)));
    }

    private MaintenanceResponse maintenanceResponse(DroneMaintenancePeriod period, Map<UUID, String> names) {
        return new MaintenanceResponse(
                period.id,
                org.hibernate.Hibernate.unproxy(period.drone, Drone.class).id,
                period.status.name(),
                period.workDescription,
                period.recordedAt,
                toDate(period.startedAt),
                toDate(period.endedAt),
                period.openedBy,
                names.get(period.openedBy),
                period.closedBy,
                period.closedBy == null ? null : names.get(period.closedBy),
                period.maintenanceNotes,
                period.closeReason,
                period.requiredBatteryCountAtClose,
                period.installedBatteryCountAtClose,
                records.parts(period.id));
    }

    private Instant toInstant(LocalDate date) {
        return date.atStartOfDay(clock.getZone()).toInstant();
    }

    private LocalDate toDate(Instant instant) {
        return instant == null ? null : LocalDate.ofInstant(instant, clock.getZone());
    }

    private DroneMaintenancePeriod findMaintenance(UUID drone, UUID id) {
        return maintenance
                .findByIdAndDroneId(id, drone)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "MAINTENANCE_NOT_FOUND", "Maintenance period was not found"));
    }

    private boolean hasOpenMaintenance(UUID id) {
        return maintenance.existsByDroneIdAndStatus(id, DroneMaintenancePeriod.Status.OPEN);
    }

    private void requireNoOpenMaintenance(UUID id) {
        if (hasOpenMaintenance(id)) throw conflict("MAINTENANCE_OPEN", "The drone already has open maintenance");
    }

    private void requireStatus(Drone drone, DroneStatus expected) {
        if (drone.status != expected) throw conflict("DRONE_INVALID_STATUS", "The drone has an incompatible status");
    }

    private void requireMaintainable(Drone drone) {
        if (drone.status != DroneStatus.AVAILABLE && drone.status != DroneStatus.UNAVAILABLE) {
            throw conflict("DRONE_INVALID_STATUS", "The drone is in mission or retired");
        }
    }

    private Drone lockedDrone(UUID id) {
        return drones.findForUpdate(id).orElseThrow(FleetLifecycleService::missingDrone);
    }

    static int requiredBatteries(Drone drone) {
        var profile = org.hibernate.Hibernate.unproxy(drone.uavProfile, UavProfile.class);
        return org.hibernate.Hibernate.unproxy(profile.currentVersion, UavProfileVersion.class).batteryCount;
    }

    private boolean batteriesReady(Drone drone, List<InstalledBattery> batteries) {
        var profile = org.hibernate.Hibernate.unproxy(drone.uavProfile, UavProfile.class);
        return batteries.size() >= requiredBatteries(drone)
                && batteries.stream().allMatch(b -> b.active() && profile.id.equals(b.uavProfileId()));
    }

    private static ApiException missingDrone() {
        return new ApiException(HttpStatus.NOT_FOUND, "DRONE_NOT_FOUND", "Drone was not found");
    }

    private static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }
}
