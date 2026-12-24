package com.fivebros.backend.area.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fivebros.backend.area.BoundarySource;

public record BoundaryRequest(
        @NotNull PolygonGeometry boundary,

        @Schema(description = "MANUAL_COORDINATES (default)")
        BoundarySource boundarySource,

        @Min(0) @Schema(description = "Required for saving a replacement boundary; omitted for preview")
        Long version,

        @Size(max = 2000) String reason) {}
