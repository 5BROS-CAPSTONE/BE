package com.fivebros.backend.mission.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Một tham số tác nghiệp, ví dụ độ cao bay: key để máy đọc, label và unit để người đọc. */
public record OperatingParameter(
        @NotNull @Pattern(regexp = "[a-z0-9_]{1,80}") String key,
        @NotBlank @Size(max = 80) String label,
        @NotNull @Size(max = 20) String unit,
        @NotNull @Digits(integer = 9, fraction = 4) BigDecimal value) {}
