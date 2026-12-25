package com.fivebros.backend.fleet.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import com.fivebros.backend.fleet.dto.FleetLifecycleDtos.InstalledBattery;

public final class BatteryDtos {
    private BatteryDtos() {}

    public enum Status {
        UNASSIGNED,
        INSTALLED,
        RETIRED
    }

    public record CreateBattery(
            @NotBlank @Size(max = 100) String serial,
            @NotNull UUID uavProfileId,

            @NotNull @Positive @Digits(integer = 12, fraction = 6)
            BigDecimal nominalCapacityAh,

            @NotNull @DecimalMin("0") @DecimalMax("100") BigDecimal initialSohPercent,
            @NotNull LocalDate measuredOn,
            LocalDate firstUsedOn) {}

    public record UpdateBattery(
            @NotBlank @Size(max = 100) String serial,
            @NotNull UUID uavProfileId,

            @NotNull @Positive @Digits(integer = 12, fraction = 6)
            BigDecimal nominalCapacityAh,

            @NotNull @PositiveOrZero Long version) {}

    public record RetireBattery(@NotNull @PositiveOrZero Long version) {}

    public record BatterySummary(
            UUID id,
            String serial,
            UUID uavProfileId,
            String uavModel,
            BigDecimal nominalCapacityAh,
            LocalDate firstUsedOn,
            Status status,
            UUID droneId,
            String droneName,
            Integer slot,
            BigDecimal sohPercent,
            Instant sohMeasuredAt,
            Boolean sohExpired,
            Instant createdAt,
            UUID createdBy,
            String createdByName,
            Instant deactivatedAt,
            long version) {}

    public record BatteryDetails(
            BatterySummary battery, List<SohReading> sohHistory, List<Installation> installationHistory) {}

    public record SohReading(
            UUID id, BigDecimal percent, Instant measuredAt, String source, UUID measuredBy, String measuredByName) {}

    public record RecordSoh(
            @NotNull @DecimalMin("0") @DecimalMax("100") BigDecimal percent,
            @NotNull LocalDate measuredOn) {}

    public record SohUpdate(SohReading reading, boolean effectiveSohChanged) {}

    public record SohImportError(int row, String serial, String code) {}

    public record SohImportResult(UUID batchId, int totalRows, int savedRows, List<SohImportError> errors) {}

    public record Installation(
            UUID id,
            UUID droneId,
            String droneName,
            int slot,
            Instant installedAt,
            UUID installedBy,
            String installedByName,
            Instant removedAt,
            UUID removedBy,
            String removedByName,
            String reason) {}

    public record SlotAssignment(
            @NotNull UUID batteryId, @NotNull @Positive Integer slot) {}

    public record InstallBatteries(@NotEmpty List<@NotNull @Valid SlotAssignment> assignments) {}

    public record ReplaceBattery(
            @NotNull UUID batteryId, @Size(max = 2000) String reason) {}

    public record BatterySet(UUID droneId, int requiredCount, List<InstalledBattery> installedBatteries) {}
}
