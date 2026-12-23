package com.fivebros.backend.fleet;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import jakarta.persistence.*;

@Entity
@Table(name = "uav_profile_versions")
public class UavProfileVersion {
    @Id
    UUID id;

    @Column(nullable = false, updatable = false)
    UUID uavProfileId;

    @Column(nullable = false, updatable = false)
    int versionNo;

    @Column(nullable = false, updatable = false)
    UUID createdBy;

    @Column(nullable = false, updatable = false)
    Instant createdAt;

    @Column(columnDefinition = "text")
    String changeReason;

    @Column(name = "operating_width_m")
    BigDecimal operatingWidthM;

    UUID verifiedBy;

    Instant verifiedAt;

    @Column(name = "empty_weight_kg", precision = 18, scale = 6)
    BigDecimal emptyWeightKg;

    @Column(name = "max_takeoff_weight_kg", precision = 18, scale = 6)
    BigDecimal maxTakeoffWeightKg;

    @Column(name = "max_payload_kg", precision = 18, scale = 6)
    BigDecimal maxPayloadKg;

    @Column(name = "battery_capacity_ah", precision = 18, scale = 6)
    BigDecimal batteryCapacityAh;

    @Column(name = "battery_energy_wh", precision = 18, scale = 6)
    BigDecimal batteryEnergyWh;

    @Column(name = "max_wind_speed_mps", precision = 18, scale = 6)
    BigDecimal maxWindSpeedMps;

    @Column(name = "min_operating_temperature_c", precision = 18, scale = 6)
    BigDecimal minOperatingTemperatureC;

    @Column(name = "max_operating_temperature_c", precision = 18, scale = 6)
    BigDecimal maxOperatingTemperatureC;

    @Column(name = "max_speed_mps", precision = 18, scale = 6)
    BigDecimal maxSpeedMps;

    @Column(name = "max_flight_time_minutes", precision = 18, scale = 6)
    BigDecimal maxFlightTimeMinutes;

    @Column(name = "reserve_energy_wh", precision = 18, scale = 6)
    BigDecimal reserveEnergyWh;

    @Column(name = "energy_consumption_wh_per_km", precision = 18, scale = 6)
    BigDecimal energyConsumptionWhPerKm;

    @Column(nullable = false)
    Integer batteryCount;

    @ElementCollection
    @org.hibernate.annotations.BatchSize(size = 100)
    @CollectionTable(name = "uav_profile_capabilities", joinColumns = @JoinColumn(name = "uav_profile_version_id"))
    @Column(name = "capability", nullable = false, length = 64)
    @OrderBy
    Set<String> capabilities = new TreeSet<>();

    @Column(length = 2000)
    String sourceUrl;

    LocalDate sourceAccessedOn;

    @Column(length = 160)
    String sourceRecordedBy;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    ProfileDataStatus dataStatus;

    protected UavProfileVersion() {}

    UavProfileVersion(
            UUID profileId,
            int versionNo,
            UUID actor,
            Instant now,
            UavProfileRequest request,
            UavProfileVersion previous) {
        id = UUID.randomUUID();
        this.uavProfileId = profileId;
        this.versionNo = versionNo;
        createdBy = actor;
        createdAt = now;
        changeReason = previous == null ? null : UavProfile.clean(request.changeReason());
        operatingWidthM = previous == null ? null : previous.operatingWidthM;
        ProfileSpecifications specs = request.specifications();
        emptyWeightKg = specs.emptyWeightKg();
        maxTakeoffWeightKg = specs.maxTakeoffWeightKg();
        maxPayloadKg = specs.maxPayloadKg();
        batteryCapacityAh = specs.batteryCapacityAh();
        batteryEnergyWh = specs.batteryEnergyWh();
        maxWindSpeedMps = specs.maxWindSpeedMps();
        minOperatingTemperatureC = specs.minOperatingTemperatureC();
        maxOperatingTemperatureC = specs.maxOperatingTemperatureC();
        maxSpeedMps = specs.maxSpeedMps();
        maxFlightTimeMinutes = specs.maxFlightTimeMinutes();
        reserveEnergyWh = specs.reserveEnergyWh();
        energyConsumptionWhPerKm = specs.energyConsumptionWhPerKm();
        batteryCount = specs.batteryCount();
        request.capabilities().forEach(value -> capabilities.add(value.toUpperCase(Locale.ROOT)));
        sourceUrl = UavProfile.clean(request.sourceUrl());
        sourceAccessedOn = request.sourceAccessedOn();
        dataStatus = request.dataStatus() == ProfileDataStatus.DATASHEET_INCOMPLETE
                ? ProfileDataStatus.DATASHEET_INCOMPLETE
                : ProfileDataStatus.UNVERIFIED;
    }

    ProfileSpecifications specifications() {
        return new ProfileSpecifications(
                emptyWeightKg,
                maxTakeoffWeightKg,
                maxPayloadKg,
                batteryCapacityAh,
                batteryEnergyWh,
                maxWindSpeedMps,
                minOperatingTemperatureC,
                maxOperatingTemperatureC,
                maxSpeedMps,
                maxFlightTimeMinutes,
                reserveEnergyWh,
                energyConsumptionWhPerKm,
                batteryCount);
    }
}
