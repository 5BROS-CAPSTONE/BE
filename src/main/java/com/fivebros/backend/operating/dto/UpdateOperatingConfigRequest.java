package com.fivebros.backend.operating.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

public record UpdateOperatingConfigRequest(
        @NotNull @Valid OperatingValues values,
        @NotBlank @Size(max = 300) String reason,

        @Schema(description = "versionNo đang áp dụng lúc mở màn; 0 khi chưa có bản nào") @NotNull @PositiveOrZero
        Integer baseVersionNo) {}
