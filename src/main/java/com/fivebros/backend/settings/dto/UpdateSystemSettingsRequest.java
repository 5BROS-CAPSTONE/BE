package com.fivebros.backend.settings.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fivebros.backend.common.validation.PhoneNumber;

/** Mức tối thiểu và tối đa phải khớp các ràng buộc CHECK của bảng system_settings. */
public record UpdateSystemSettingsRequest(
        @NotBlank @Size(max = 160) String organizationName,

        @Pattern(regexp = PhoneNumber.PATTERN, message = PhoneNumber.MESSAGE)
        String contactPhone,

        @Email @Size(max = 254) String contactEmail,
        @NotNull @Min(1) @Max(24) Integer sessionHours,
        @NotNull @Min(3) @Max(10) Integer loginMaxFailures,
        @NotNull @Min(5) @Max(120) Integer loginBlockMinutes,
        @NotNull @Min(1) @Max(168) Integer activationLinkHours,
        @NotNull @Min(1) @Max(50) Integer pdfMaxMb,
        @NotNull Boolean maintenanceEnabled,

        @Schema(description = "Bắt buộc khi maintenanceEnabled = true") @Size(max = 300)
        String maintenanceMessage,

        @Schema(description = "Lý do thay đổi, ghi vào nhật ký") @NotBlank @Size(max = 300)
        String reason,

        @NotNull @PositiveOrZero Long version) {}
