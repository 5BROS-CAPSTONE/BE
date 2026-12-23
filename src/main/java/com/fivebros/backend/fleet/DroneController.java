package com.fivebros.backend.fleet;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.fleet.dto.FleetLifecycleDtos.*;
import com.fivebros.backend.planning.FleetPlanImpact.AssessmentImpact;

@Validated
@RestController
@RequestMapping("/api/v1/drones")
@Tag(
        name = "Fleet - Drones",
        description = "FLT-02/03. Physical drone inventory; TECHNICIAN/ADMIN write, MANAGER also reads.")
public class DroneController {
    private final FleetService fleet;
    private final FleetLifecycleService lifecycle;

    public DroneController(FleetService fleet, FleetLifecycleService lifecycle) {
        this.fleet = fleet;
        this.lifecycle = lifecycle;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('drone:read')")
    @Operation(summary = "Search drones by name/serial and filter by status and UAV Profile")
    public PageResponse<DroneResponse> list(
            @RequestParam(defaultValue = "") @Size(max = 160) String search,
            @RequestParam(required = false) DroneStatus status,
            @RequestParam(required = false) UUID uavProfileId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return fleet.listDrones(search, status, uavProfileId, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('drone:read')")
    @Operation(summary = "Get drone details including UAV Profile and battery integration availability")
    public DroneResponse get(@PathVariable UUID id) {
        return fleet.getDrone(id);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('drone:create')")
    @Operation(
            summary = "Register a physical drone",
            description =
                    "Requires an active UAV Profile and a unique serial. The drone starts UNAVAILABLE without batteries.")
    @ApiResponse(responseCode = "201", description = "Drone registered")
    public ResponseEntity<DroneResponse> create(
            @Valid @RequestBody DroneRequest request, @AuthenticationPrincipal Jwt jwt) {
        DroneResponse response = fleet.createDrone(UUID.fromString(jwt.getSubject()), request);
        return ResponseEntity.created(URI.create("/api/v1/drones/" + response.id()))
                .body(response);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('drone:update')")
    @Operation(
            summary = "Update name or UAV Profile",
            description =
                    "Requires current version. The serial is immutable and changing the profile is blocked while in mission.")
    @ApiResponse(responseCode = "409", description = "Version, serial or lifecycle conflict")
    public DroneResponse update(
            @PathVariable UUID id, @Valid @RequestBody DroneRequest request, @AuthenticationPrincipal Jwt jwt) {
        return fleet.updateDrone(UUID.fromString(jwt.getSubject()), id, request);
    }

    @GetMapping("/counts")
    @PreAuthorize("hasAuthority('drone:read')")
    public DroneCounts counts() {
        return lifecycle.counts();
    }

    @GetMapping("/{id}/lifecycle")
    @PreAuthorize("hasAuthority('drone:read')")
    public DroneLifecycle lifecycle(@PathVariable UUID id) {
        return lifecycle.lifecycle(id);
    }

    @GetMapping("/{id}/assessment-impact")
    @PreAuthorize("hasAuthority('drone:update')")
    public List<AssessmentImpact> assessmentImpact(@PathVariable UUID id) {
        return lifecycle.impact(id);
    }

    @PostMapping("/{id}/unavailable")
    @PreAuthorize("hasAuthority('drone:update')")
    public DroneResponse unavailable(
            @PathVariable UUID id, @Valid @RequestBody TransitionRequest request, @AuthenticationPrincipal Jwt jwt) {
        return lifecycle.makeUnavailable(UUID.fromString(jwt.getSubject()), id, request);
    }

    @PostMapping("/{id}/available")
    @Operation(summary = "Return an unavailable drone to service after checking its installed batteries")
    @PreAuthorize("hasAuthority('drone:update')")
    public DroneResponse reopen(
            @PathVariable UUID id, @Valid @RequestBody TransitionRequest request, @AuthenticationPrincipal Jwt jwt) {
        return lifecycle.reopen(UUID.fromString(jwt.getSubject()), id, request);
    }

    @PostMapping("/{id}/retire")
    @PreAuthorize("hasAuthority('drone:update')")
    public DroneResponse retire(
            @PathVariable UUID id, @Valid @RequestBody TransitionRequest request, @AuthenticationPrincipal Jwt jwt) {
        return lifecycle.retire(UUID.fromString(jwt.getSubject()), id, request);
    }

    @GetMapping("/{id}/maintenance")
    @PreAuthorize("hasAuthority('drone:read')")
    public PageResponse<MaintenanceResponse> maintenanceHistory(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return lifecycle.maintenanceHistory(id, page, size);
    }

    @GetMapping("/{id}/maintenance/{maintenanceId}")
    @PreAuthorize("hasAuthority('drone:read')")
    public MaintenanceResponse maintenanceDetails(@PathVariable UUID id, @PathVariable UUID maintenanceId) {
        return lifecycle.maintenanceDetails(id, maintenanceId);
    }

    @PostMapping("/{id}/maintenance")
    @PreAuthorize("hasAuthority('drone:update')")
    @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public MaintenanceResponse startMaintenance(
            @PathVariable UUID id, @Valid @RequestBody MaintenanceStart request, @AuthenticationPrincipal Jwt jwt) {
        return lifecycle.startMaintenance(UUID.fromString(jwt.getSubject()), id, request);
    }

    @PostMapping("/{id}/maintenance/{maintenanceId}/close")
    @PreAuthorize("hasAuthority('drone:update')")
    public MaintenanceResponse closeMaintenance(
            @PathVariable UUID id,
            @PathVariable UUID maintenanceId,
            @Valid @RequestBody MaintenanceClose request,
            @AuthenticationPrincipal Jwt jwt) {
        return lifecycle.closeMaintenance(UUID.fromString(jwt.getSubject()), id, maintenanceId, request);
    }
}
