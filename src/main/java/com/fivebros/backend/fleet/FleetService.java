package com.fivebros.backend.fleet;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;

import jakarta.persistence.EntityManager;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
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
public class FleetService {
    private final UavProfileRepository profiles;
    private final DroneRepository drones;
    private final Clock clock;
    private final EntityManager entityManager;
    private final AuditService audit;
    private final UavProfileVersionRepository revisions;
    private final FleetLifecycleRepository records;
    private final FleetPlanImpact impact;

    public FleetService(
            UavProfileRepository profiles,
            DroneRepository drones,
            Clock clock,
            EntityManager entityManager,
            AuditService audit,
            UavProfileVersionRepository revisions,
            FleetLifecycleRepository records,
            FleetPlanImpact impact) {
        this.profiles = profiles;
        this.drones = drones;
        this.clock = clock;
        this.entityManager = entityManager;
        this.audit = audit;
        this.revisions = revisions;
        this.records = records;
        this.impact = impact;
    }

    private Object profileSnapshot(UavProfileResponse profile) {
        return audit.pick(
                profile, "manufacturer", "modelName", "specifications", "capabilities", "dataStatus", "version");
    }

    private Object droneSnapshot(DroneResponse drone) {
        var snapshot = audit.pick(drone, "serial", "name", "status", "version");
        if (drone.uavProfile() != null) {
            snapshot.put("uavProfileId", drone.uavProfile().id().toString());
            snapshot.put(
                    "uavProfile",
                    drone.uavProfile().manufacturer() + " " + drone.uavProfile().modelName());
        }
        return snapshot;
    }

    public PageResponse<UavProfileResponse> listProfiles(String search, Boolean active, int page, int size) {
        String term = search.strip().toLowerCase(Locale.ROOT);
        Specification<UavProfile> filter = (root, query, cb) -> cb.or(
                cb.gt(cb.locate(cb.lower(root.get("manufacturer")), term), 0),
                cb.gt(cb.locate(cb.lower(root.get("modelName")), term), 0));
        if (active != null) {
            filter = filter.and((root, query, cb) ->
                    active ? cb.isNull(root.get("deactivatedAt")) : cb.isNotNull(root.get("deactivatedAt")));
        }
        return PageResponse.from(profiles.findAll(filter, paging(page, size)).map(this::profileResponse));
    }

    public UavProfileResponse getProfile(UUID id) {
        return profileResponse(findProfile(id));
    }

    @Transactional
    public UavProfileResponse createProfile(UUID actor, UavProfileRequest request) {
        validateProfile(request);
        Instant now = clock.instant();
        UavProfile profile = new UavProfile(actor, now, request);
        uniqueProfile(profile.identityKey, profile.id);
        entityManager.persist(profile);
        UavProfileVersion initial = new UavProfileVersion(profile.id, 1, actor, now, request, null);
        entityManager.persist(initial);
        entityManager.flush();
        profiles.selectInitialVersion(profile.id, initial.id);
        entityManager.refresh(profile);
        UavProfileResponse created = UavProfileResponse.from(profile, 0L);
        audit.record(actor, Entity.UAV_PROFILE, created.id(), Action.CREATE, null, profileSnapshot(created), null);
        return created;
    }

    @Transactional
    public UavProfileResponse updateProfile(UUID actor, UUID id, UavProfileRequest request) {
        UavProfile profile = profiles.findForUpdate(id).orElseThrow(FleetService::missingProfile);
        checkVersion(profile, request.version());
        requireActive(profile);
        if (!profile.manufacturer.equals(request.manufacturer().strip())
                || !profile.modelName.equals(request.modelName().strip())) {
            throw badRequest("UAV_PROFILE_IMMUTABLE_IDENTITY", "Manufacturer and model cannot be changed");
        }
        validateProfile(request);
        Object before = profileSnapshot(UavProfileResponse.from(profile));
        Instant now = clock.instant();
        UavProfileVersion previous = currentVersion(profile);
        if (!previous.batteryCount.equals(request.specifications().batteryCount())
                && drones.existsByUavProfileIdAndStatusNot(id, DroneStatus.RETIRED)) {
            throw conflict("UAV_PROFILE_IN_USE", "Battery count is locked while non-retired drones use this profile");
        }
        UavProfileVersion version =
                new UavProfileVersion(profile.id, previous.versionNo + 1, actor, now, request, previous);
        entityManager.persist(version);
        profile.update(request, actor, now);
        profile.currentVersion = version;
        profiles.flush();
        UavProfileResponse updated = profileResponse(profile);
        audit.record(
                actor, Entity.UAV_PROFILE, id, Action.UPDATE, before, profileSnapshot(updated), version.changeReason);
        impact.invalidate(id, true, false, "UAV_PROFILE_REVISED", actor, now);
        return updated;
    }

    public PageResponse<DroneResponse> listDrones(
            String search, DroneStatus status, UUID profileId, int page, int size) {
        String term = search.strip().toLowerCase(Locale.ROOT);
        Specification<Drone> filter = (root, query, cb) -> {
            var predicate = cb.or(
                    cb.gt(cb.locate(cb.lower(root.get("name")), term), 0),
                    cb.gt(cb.locate(cb.lower(root.get("serial")), term), 0));
            if (status != null) predicate = cb.and(predicate, cb.equal(root.get("status"), status));
            if (profileId != null)
                predicate = cb.and(predicate, cb.equal(root.get("uavProfile").get("id"), profileId));
            return predicate;
        };
        return PageResponse.from(drones.findAll(filter, paging(page, size)).map(this::droneResponse));
    }

    public DroneResponse getDrone(UUID id) {
        return droneResponse(findDrone(id));
    }

    @Transactional
    public DroneResponse createDrone(UUID actor, DroneRequest request) {
        UavProfile profile = profiles.findForUpdate(request.uavProfileId()).orElseThrow(FleetService::missingProfile);
        requireActive(profile);
        Instant now = clock.instant();
        Drone drone = new Drone(actor, now, request, profile);
        uniqueSerial(drone.serialKey, drone.id);
        drones.saveAndFlush(drone);
        records.recordStatus(drone.id, "CREATED", drone.status, drone.unavailableReasonCode, null, actor, now, null);
        DroneResponse created = droneResponse(drone);
        audit.record(actor, Entity.DRONE, created.id(), Action.CREATE, null, droneSnapshot(created), null);
        return created;
    }

    @Transactional
    public DroneResponse updateDrone(UUID actor, UUID id, DroneRequest request) {
        Drone drone = drones.findForUpdate(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "DRONE_NOT_FOUND", "Drone was not found"));
        checkVersion(drone, request.version());
        if (drone.status == DroneStatus.RETIRED) {
            throw conflict("DRONE_NOT_EDITABLE", "A retired drone cannot be edited");
        }
        if (!drone.serial.equals(request.serial().strip())) {
            throw conflict("DRONE_SERIAL_IMMUTABLE", "Serial cannot be changed");
        }
        UavProfile profile = org.hibernate.Hibernate.unproxy(drone.uavProfile, UavProfile.class);
        boolean changedProfile = !profile.id.equals(request.uavProfileId());
        if (changedProfile) {
            if (drone.status == DroneStatus.IN_MISSION) {
                throw conflict("DRONE_NOT_EDITABLE", "The profile cannot change while the drone is in mission");
            }
            profile = profiles.findForUpdate(request.uavProfileId()).orElseThrow(FleetService::missingProfile);
            requireActive(profile);
            validateNewProfileBatteries(drone, profile);
        }
        Object before = droneSnapshot(droneResponse(drone));
        Instant now = clock.instant();
        drone.update(request, profile, actor, now);
        drones.flush();
        DroneResponse updated = droneResponse(drone);
        audit.record(actor, Entity.DRONE, id, Action.UPDATE, before, droneSnapshot(updated), null);
        if (changedProfile) impact.invalidate(id, false, false, "DRONE_PROFILE_CHANGED", actor, now);
        return updated;
    }

    public ProfileLifecycle profileLifecycle(UUID id) {
        return profileLifecycle(findProfile(id));
    }

    public ProfileCounts profileCounts() {
        return new ProfileCounts(
                profiles.count(), profiles.countByDeactivatedAtIsNull(), drones.countByStatusNot(DroneStatus.RETIRED));
    }

    public PageResponse<ProfileRevision> profileVersions(UUID id, int page, int size) {
        UUID current = currentVersion(findProfile(id)).id;
        var versions = revisions
                .findAllByUavProfileId(id, PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "versionNo")))
                .map(this::unproxyVersion);
        var names = records.actorNames(versions.stream().map(version -> version.createdBy));
        return PageResponse.from(
                versions.map(version -> profileRevision(version, current, names.get(version.createdBy))));
    }

    public ProfileRevision profileVersion(UUID id, int versionNo) {
        UUID current = currentVersion(findProfile(id)).id;
        return revisions
                .findByUavProfileIdAndVersionNo(id, versionNo)
                .map(this::unproxyVersion)
                .map(version -> profileRevision(
                        version,
                        current,
                        records.actorNames(Stream.of(version.createdBy)).get(version.createdBy)))
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "UAV_PROFILE_VERSION_NOT_FOUND", "UAV Profile version was not found"));
    }

    public List<AssessmentImpact> profileImpact(UUID id) {
        findProfile(id);
        return impact.preview(id, true);
    }

    @Transactional
    public ProfileLifecycle retireProfile(UUID actor, UUID id, TransitionRequest request) {
        UavProfile profile = profiles.findForUpdate(id).orElseThrow(FleetService::missingProfile);
        checkVersion(profile, request.version());
        requireActive(profile);
        if (drones.existsByUavProfileIdAndStatusNot(id, DroneStatus.RETIRED)) {
            throw conflict("UAV_PROFILE_IN_USE", "Retire or reassign the drones using this profile first");
        }
        Instant now = clock.instant();
        profile.deactivatedAt = now;
        profile.deactivatedBy = actor;
        profile.deactivationReason = UavProfile.clean(request.reason());
        profile.touch(actor, now);
        audit.record(
                actor,
                Entity.UAV_PROFILE,
                id,
                Action.UPDATE,
                java.util.Map.of("active", true),
                java.util.Map.of("active", false),
                profile.deactivationReason);
        return profileLifecycle(profile);
    }

    private ProfileLifecycle profileLifecycle(UavProfile profile) {
        var activeDrones =
                drones.findAllByUavProfileIdAndStatusNotOrderByNameAscIdAsc(profile.id, DroneStatus.RETIRED).stream()
                        .map(drone -> new DroneSummary(drone.id, drone.name, drone.serial, drone.status))
                        .toList();
        return new ProfileLifecycle(
                profile.deactivatedAt == null,
                profile.deactivatedAt,
                profile.deactivatedBy,
                profile.deactivationReason,
                currentVersion(profile).versionNo,
                activeDrones);
    }

    private UavProfileVersion currentVersion(UavProfile profile) {
        return org.hibernate.Hibernate.unproxy(profile.currentVersion, UavProfileVersion.class);
    }

    private UavProfileVersion unproxyVersion(UavProfileVersion version) {
        return org.hibernate.Hibernate.unproxy(version, UavProfileVersion.class);
    }

    private ProfileRevision profileRevision(UavProfileVersion version, UUID current, String createdByName) {
        return new ProfileRevision(
                version.id,
                version.versionNo,
                version.id.equals(current),
                version.createdBy,
                createdByName,
                version.createdAt,
                version.changeReason,
                version.specifications(),
                version.capabilities.stream().sorted().toList(),
                version.sourceUrl,
                version.sourceAccessedOn,
                version.sourceRecordedBy,
                version.dataStatus);
    }

    private void validateNewProfileBatteries(Drone drone, UavProfile profile) {
        List<InstalledBattery> installed = records.installedBatteries(drone.id);
        if (installed.isEmpty() && drone.status == DroneStatus.UNAVAILABLE) return;
        if (installed.size() != currentVersion(profile).batteryCount
                || installed.stream()
                        .anyMatch(battery ->
                                !battery.active() || !battery.uavProfileId().equals(profile.id))) {
            throw conflict("DRONE_BATTERIES_INCOMPATIBLE", "Remove incompatible batteries before changing the profile");
        }
    }

    private UavProfileResponse profileResponse(UavProfile profile) {
        return UavProfileResponse.from(
                profile, drones.countByUavProfileIdAndStatusNot(profile.id, DroneStatus.RETIRED));
    }

    private DroneResponse droneResponse(Drone drone) {
        return DroneResponse.from(
                drone,
                records.installedBatteries(drone.id).stream()
                        .map(InstalledBattery::id)
                        .toList(),
                records.reservations(drone.id));
    }

    private void requireActive(UavProfile profile) {
        if (profile.deactivatedAt != null) throw conflict("UAV_PROFILE_RETIRED", "The UAV Profile is retired");
    }

    private void validateProfile(UavProfileRequest request) {
        ProfileSpecifications specs = request.specifications();
        if (specs.emptyWeightKg() == null
                || specs.maxTakeoffWeightKg() == null
                || specs.maxPayloadKg() == null
                || specs.batteryCapacityAh() == null
                || specs.maxWindSpeedMps() == null
                || specs.minOperatingTemperatureC() == null
                || specs.maxOperatingTemperatureC() == null
                || specs.maxSpeedMps() == null
                || specs.maxFlightTimeMinutes() == null) {
            throw badRequest("REQUIRED_PROFILE_SPECIFICATIONS", "Fill in the required UAV Profile specifications");
        }
        if (specs.maxPayloadKg().signum() <= 0 || specs.maxWindSpeedMps().signum() <= 0) {
            throw badRequest("INVALID_PROFILE_SPECIFICATIONS", "Payload and wind limits must be positive");
        }
        if (request.sourceAccessedOn() != null && request.sourceAccessedOn().isAfter(LocalDate.now(clock))) {
            throw badRequest("INVALID_SOURCE_DATE", "The source access date cannot be in the future");
        }
        if (specs.minOperatingTemperatureC().compareTo(specs.maxOperatingTemperatureC()) >= 0) {
            throw badRequest("INVALID_TEMPERATURE_RANGE", "Minimum operating temperature must be below maximum");
        }
        if (specs.emptyWeightKg().compareTo(specs.maxTakeoffWeightKg()) >= 0
                || specs.maxPayloadKg().compareTo(specs.maxTakeoffWeightKg()) > 0) {
            throw badRequest("INVALID_WEIGHT_LIMITS", "MTOW must exceed empty weight and must not be below payload");
        }
        String sourceUrl = UavProfile.clean(request.sourceUrl());
        if (sourceUrl != null) {
            try {
                URI uri = URI.create(sourceUrl);
                if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                        || uri.getHost() == null
                        || uri.getUserInfo() != null) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException exception) {
                throw badRequest("INVALID_SOURCE_URL", "sourceUrl must be an absolute HTTP(S) URL without credentials");
            }
        }
        long distinct = request.capabilities().stream()
                .map(value -> value.toUpperCase(Locale.ROOT))
                .distinct()
                .count();
        if (distinct != request.capabilities().size()) {
            throw badRequest("DUPLICATE_CAPABILITY", "Capability codes must be unique ignoring case");
        }
    }

    private void uniqueProfile(String key, UUID id) {
        if (profiles.existsByIdentityKeyAndIdNot(key, id)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "UAV_PROFILE_EXISTS",
                    "A profile with this manufacturer and model already exists");
        }
    }

    private void uniqueSerial(String key, UUID id) {
        if (drones.existsBySerialKeyAndIdNot(key, id)) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "DRONE_SERIAL_EXISTS", "A drone with this serial already exists");
        }
    }

    private UavProfile findProfile(UUID id) {
        return profiles.findById(id).orElseThrow(FleetService::missingProfile);
    }

    private static ApiException missingProfile() {
        return new ApiException(HttpStatus.NOT_FOUND, "UAV_PROFILE_NOT_FOUND", "UAV Profile was not found");
    }

    private Drone findDrone(UUID id) {
        return drones.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "DRONE_NOT_FOUND", "Drone was not found"));
    }

    static void checkVersion(FleetRecord record, Long version) {
        if (version == null) throw badRequest("VERSION_REQUIRED", "Supply the latest version when updating");
        if (!version.equals(record.version)) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "Data has changed; reload before updating");
        }
    }

    private PageRequest paging(int page, int size) {
        return PageRequest.of(
                page, size, Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by("id")));
    }

    private static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    private static ApiException badRequest(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }
}
