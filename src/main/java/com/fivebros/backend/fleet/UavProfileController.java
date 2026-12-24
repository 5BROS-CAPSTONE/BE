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
@RequestMapping("/api/v1/uav-profiles")
@Tag(
        name = "Fleet - UAV Profiles",
        description = "FLT-01. Shared model specifications; EXPERT/TECHNICIAN/ADMIN write, MANAGER also reads.")
public class UavProfileController {
    private final FleetService fleet;

    public UavProfileController(FleetService fleet) {
        this.fleet = fleet;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('uav-profile:read')")
    @Operation(summary = "Search UAV Profiles by manufacturer or model")
    public PageResponse<UavProfileResponse> list(
            @RequestParam(defaultValue = "") @Size(max = 160) String search,
            @RequestParam(required = false) Boolean active,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return fleet.listProfiles(search, active, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('uav-profile:read')")
    @Operation(summary = "Read a UAV Profile with technical units and datasheet provenance")
    public UavProfileResponse get(@PathVariable UUID id) {
        return fleet.getProfile(id);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('uav-profile:create')")
    @Operation(
            summary = "Create a UAV Profile",
            description = "Required specifications and capabilities are validated. The initial revision is v1.")
    @ApiResponse(responseCode = "201", description = "Profile created")
    public ResponseEntity<UavProfileResponse> create(
            @Valid @RequestBody UavProfileRequest request, @AuthenticationPrincipal Jwt jwt) {
        UavProfileResponse response = fleet.createProfile(UUID.fromString(jwt.getSubject()), request);
        return ResponseEntity.created(URI.create("/api/v1/uav-profiles/" + response.id()))
                .body(response);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('uav-profile:update')")
    @Operation(
            summary = "Replace a UAV Profile",
            description =
                    "Requires current version. Creates a new immutable revision. Source metadata is recorded on that revision.")
    @ApiResponse(responseCode = "409", description = "Version or identity conflict")
    public UavProfileResponse update(
            @PathVariable UUID id, @Valid @RequestBody UavProfileRequest request, @AuthenticationPrincipal Jwt jwt) {
        return fleet.updateProfile(UUID.fromString(jwt.getSubject()), id, request);
    }

    @GetMapping("/counts")
    @PreAuthorize("hasAuthority('uav-profile:read')")
    public ProfileCounts counts() {
        return fleet.profileCounts();
    }

    @GetMapping("/{id}/lifecycle")
    @PreAuthorize("hasAuthority('uav-profile:read')")
    public ProfileLifecycle lifecycle(@PathVariable UUID id) {
        return fleet.profileLifecycle(id);
    }

    @GetMapping("/{id}/versions")
    @PreAuthorize("hasAuthority('uav-profile:read')")
    public PageResponse<ProfileRevision> versions(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return fleet.profileVersions(id, page, size);
    }

    @GetMapping("/{id}/versions/{versionNo}")
    @PreAuthorize("hasAuthority('uav-profile:read')")
    public ProfileRevision version(@PathVariable UUID id, @PathVariable @Positive int versionNo) {
        return fleet.profileVersion(id, versionNo);
    }

    @GetMapping("/{id}/assessment-impact")
    @PreAuthorize("hasAuthority('uav-profile:update')")
    public List<AssessmentImpact> assessmentImpact(@PathVariable UUID id) {
        return fleet.profileImpact(id);
    }

    @PostMapping("/{id}/retire")
    @PreAuthorize("hasAuthority('uav-profile:retire')")
    public ProfileLifecycle retire(
            @PathVariable UUID id, @Valid @RequestBody TransitionRequest request, @AuthenticationPrincipal Jwt jwt) {
        return fleet.retireProfile(UUID.fromString(jwt.getSubject()), id, request);
    }
}
