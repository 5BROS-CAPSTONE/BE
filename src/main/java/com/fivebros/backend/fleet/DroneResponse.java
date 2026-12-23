package com.fivebros.backend.fleet;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fivebros.backend.fleet.dto.FleetLifecycleDtos.Reservation;

public record DroneResponse(
        UUID id,
        String serial,
        String name,
        DroneStatus status,
        UavProfileResponse uavProfile,
        BatteryInstallationResponse batteryInstallation,
        UUID createdBy,
        UUID updatedBy,
        Instant createdAt,
        Instant updatedAt,
        long version,
        String unavailableReasonCode,
        String unavailableReasonDetail,
        List<Reservation> reservations) {
    @Schema(description = "Battery IDs for active installations ordered by slot.")
    public record BatteryInstallationResponse(boolean integrated, List<UUID> batteryIds) {}

    static DroneResponse from(Drone drone, List<UUID> installedIds, List<Reservation> reservations) {
        return new DroneResponse(
                drone.id,
                drone.serial,
                drone.name,
                drone.status,
                UavProfileResponse.from(drone.uavProfile),
                new BatteryInstallationResponse(true, installedIds),
                drone.createdBy,
                drone.updatedBy,
                drone.createdAt,
                drone.updatedAt,
                drone.version,
                drone.unavailableReasonCode,
                drone.unavailableReasonDetail,
                reservations);
    }
}
