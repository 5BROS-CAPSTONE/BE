package com.fivebros.backend.operating.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * Các con số an toàn bay do Expert nhập. Mức tối thiểu và tối đa ở đây chỉ chặn nhập nhầm (âm, quá 100%...), không
 * phải khuyến nghị chuyên môn; hệ thống không có giá trị mặc định.
 */
public record OperatingValues(
        @NotNull @Min(1) @Max(1440) Integer weatherTtlMinutes,
        @NotNull @Min(1) @Max(1440) Integer socTtlMinutes,
        @NotNull @Min(1) @Max(365) Integer sohMaxAgeDays,

        @NotNull @DecimalMin("1") @DecimalMax("99") @Digits(integer = 2, fraction = 1)
        BigDecimal energyReservePercent,

        @NotNull @DecimalMin("0.1") @DecimalMax("20") @Digits(integer = 2, fraction = 1)
        BigDecimal chargeRatePercentPerMinute,

        @NotNull @DecimalMin("1") @DecimalMax("100") @Digits(integer = 3, fraction = 1)
        BigDecimal chargeTargetPercent) {}
