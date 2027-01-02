package com.fivebros.backend.fleet.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import com.fivebros.backend.fleet.DroneStatus;
import com.fivebros.backend.fleet.ProfileDataStatus;
import com.fivebros.backend.fleet.ProfileSpecifications;

public final class FleetLifecycleDtos {
    private FleetLifecycleDtos() {}

    public record TransitionRequest(
            @NotNull @PositiveOrZero Long version,
            @Size(max = 2000) String reason) {}

    public record ProfileRevision(
            UUID id,
            int versionNo,
            boolean current,
            UUID createdBy,
            String createdByName,
            Instant createdAt,
            String changeReason,
            ProfileSpecifications specifications,
            List<String> capabilities,
            String sourceUrl,
            LocalDate sourceAccessedOn,
            String sourceRecordedBy,
            ProfileDataStatus dataStatus) {}

    public record ProfileLifecycle(
            boolean active,
            Instant deactivatedAt,
            UUID deactivatedBy,
            String deactivationReason,
            int currentVersionNo,
            List<DroneSummary> drones) {}

    public record ProfileCounts(long total, long active, long dronesUsingProfiles) {}

    public record DroneSummary(UUID id, String name, String serial, DroneStatus status) {}

    public record InstalledBattery(
            UUID id,
            String serial,
            UUID uavProfileId,
            BigDecimal nominalCapacityAh,
            int slot,
            Instant installedAt,
            BigDecimal stateOfHealth,
            boolean active) {}

    public record StatusEvent(
            String previousStatus,
            String newStatus,
            String reasonCode,
            String reasonDetail,
            UUID changedBy,
            String changedByName,
            Instant changedAt,
            UUID maintenanceId,
            UUID recordId) {}

    public record InformationChange(
            String field,
            String previousValue,
            String newValue,
            UUID changedBy,
            String changedByName,
            Instant changedAt) {}

    public record Reservation(
            UUID recordId, String ticketCode, int attemptNo, String status, Instant startsAt, Instant endsAt) {}

    public record DroneLifecycle(
            String unavailableReasonCode,
            String unavailableReasonDetail,
            Instant statusChangedAt,
            int requiredBatteryCount,
            List<InstalledBattery> installedBatteries,
            List<StatusEvent> history,
            List<InformationChange> informationChanges,
            List<Reservation> reservations,
            boolean maintenanceOpen) {}

    public record MaintenanceStart(
            @NotBlank @Size(max = 8000) String description,
            @NotNull LocalDate startedOn) {}

    public enum MaintenanceResult {
        COMPLETED,
        INCOMPLETE
    }

    public record MaintenanceClose(
            @NotNull MaintenanceResult result,
            @NotNull LocalDate endedOn,
            @Size(max = 8000) String notes,
            @Size(max = 2000) String closeReason,
            @Size(max = 100) List<@NotNull @Valid MaintenancePart> parts) {}

    public record MaintenancePart(
            @NotBlank @Size(max = 160) String name,
            @Size(max = 100) String partNumber,
            @NotNull @Positive Integer quantity,
            @Size(max = 2000) String notes) {}

    public record MaintenanceResponse(
            UUID id,
            UUID droneId,
            String status,
            String description,
            Instant recordedAt,
            LocalDate startedOn,
            LocalDate endedOn,
            UUID openedBy,
            String openedByName,
            UUID closedBy,
            String closedByName,
            String notes,
            String closeReason,
            Integer requiredBatteryCountAtClose,
            Integer installedBatteryCountAtClose,
            List<MaintenancePart> parts) {}

    public record DroneCounts(Map<DroneStatus, Long> byStatus) {}
}
