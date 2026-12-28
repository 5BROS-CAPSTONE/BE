package com.fivebros.backend.area;

import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import com.fivebros.backend.area.dto.*;
import com.fivebros.backend.area.dto.CustomerFieldDtos.*;
import com.fivebros.backend.common.PageResponse;

@RestController
@RequestMapping("/api/v1")
@Validated
@Tag(name = "Agricultural areas - Fields", description = "S7 customer fields and WGS84 boundary validation")
public class FieldController {
    private final AreaService areas;

    public FieldController(AreaService areas) {
        this.areas = areas;
    }

    @GetMapping("/fields")
    @PreAuthorize("hasRole('MANAGER') and hasAuthority('area:read')")
    public PageResponse<CustomerField> list(
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) Boolean active,
            @RequestParam(defaultValue = "") @Size(max = 160) String search,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return areas.listCustomerFields(customerId, active, search, page, size);
    }

    @GetMapping("/me/fields")
    @PreAuthorize("hasRole('CUSTOMER')")
    public PageResponse<CustomerField> mine(
            @RequestParam(required = false) Boolean active,
            @RequestParam(defaultValue = "") @Size(max = 160) String search,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @AuthenticationPrincipal Jwt jwt) {
        return areas.listCustomerFields(UUID.fromString(jwt.getSubject()), active, search, page, size);
    }

    @GetMapping("/me/fields/{fieldId}")
    @PreAuthorize("hasRole('CUSTOMER')")
    public CustomerField myField(@PathVariable UUID fieldId, @AuthenticationPrincipal Jwt jwt) {
        return areas.getCustomerField(fieldId, UUID.fromString(jwt.getSubject()));
    }

    @GetMapping("/fields/{fieldId}/details")
    @PreAuthorize("hasRole('MANAGER') and hasAuthority('area:read')")
    public CustomerField details(@PathVariable UUID fieldId) {
        return areas.getCustomerField(fieldId, null);
    }

    @GetMapping("/fields/{fieldId}/deactivation-impact")
    @PreAuthorize("hasRole('MANAGER') and hasAuthority('area:read')")
    public DeactivationImpact deactivationImpact(@PathVariable UUID fieldId) {
        return areas.previewDeactivation(fieldId);
    }

    @PostMapping("/fields")
    @PreAuthorize("hasRole('MANAGER') and hasAuthority('area:create')")
    @ResponseStatus(HttpStatus.CREATED)
    public CustomerField create(@Valid @RequestBody CreateCustomerField request, @AuthenticationPrincipal Jwt jwt) {
        return areas.createCustomerField(UUID.fromString(jwt.getSubject()), request);
    }

    @PostMapping("/fields/{fieldId}/deactivate")
    @PreAuthorize("hasRole('MANAGER') and hasAuthority('area:update')")
    public CustomerField deactivate(
            @PathVariable UUID fieldId, @Valid @RequestBody DeactivateField request, @AuthenticationPrincipal Jwt jwt) {
        return areas.deactivateField(UUID.fromString(jwt.getSubject()), fieldId, request);
    }

    @GetMapping("/fields/{fieldId}")
    @PreAuthorize("hasRole('MANAGER') and hasAuthority('area:read')")
    @Operation(
            summary = "Get field geometry, effective area and audit details",
            description =
                    "areaM2 and areaHa use the boundary when present. "
                            + "Without a boundary, perimeterM and computedAreaM2 are null; reference point does not imply a boundary.")
    public FieldResponse get(@PathVariable UUID fieldId) {
        return areas.getField(fieldId);
    }

    @PutMapping("/fields/{fieldId}")
    @PreAuthorize("hasRole('MANAGER') and hasAuthority('area:update')")
    @Operation(
            summary = "Update field profile and manual area",
            description = "Requires the current version. "
                    + "Omit declaredArea to retain it; supplying it for a field with a boundary is rejected. "
                    + "Null description/reference coordinates clear those profile values. "
                    + "Set useDeclaredArea to switch from a polygon to a declared area.")
    @ApiResponse(responseCode = "409", description = "VERSION_CONFLICT: reload before updating")
    public FieldResponse update(
            @PathVariable UUID fieldId,
            @Valid @RequestBody UpdateFieldRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return areas.updateField(UUID.fromString(jwt.getSubject()), fieldId, request);
    }

    @PostMapping("/fields/boundary/preview")
    @PreAuthorize("hasAnyAuthority('area:create','area:update')")
    @Operation(
            summary = "Validate and measure a polygon without saving",
            description =
                    "GeoJSON [longitude,latitude]. "
                            + "Server closes the ring, normalizes orientation and calculates ellipsoidal WGS84 m2/m. No client-computed measurements are used.")
    public BoundaryPreview preview(@Valid @RequestBody BoundaryRequest request) {
        return areas.previewBoundary(request);
    }

    @PutMapping("/fields/{fieldId}/boundary")
    @PreAuthorize("hasRole('MANAGER') and hasAuthority('area:update')")
    @Operation(
            summary = "Replace field boundary and recalculate measurements",
            description = "Requires version. "
                    + "Submit the GeoJSON polygon drawn on the map or entered from coordinates. "
                    + "Server revalidates on save; an invalid replacement leaves stored data unchanged.")
    @ApiResponse(responseCode = "409", description = "VERSION_CONFLICT: reload before updating")
    public FieldResponse boundary(
            @PathVariable UUID fieldId, @Valid @RequestBody BoundaryRequest request, @AuthenticationPrincipal Jwt jwt) {
        return areas.replaceBoundary(UUID.fromString(jwt.getSubject()), fieldId, request);
    }
}
