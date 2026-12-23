package com.fivebros.backend.flight.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

public final class PreflightBatteryDtos {
    private PreflightBatteryDtos() {}

    public record SocInput(
            @NotNull UUID batteryId,

            @NotNull @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 12)
            BigDecimal socPercent,

            @NotNull Instant measuredAt) {}

    public record SaveSoc(
            @NotNull @Positive Integer planVersion,
            @NotEmpty List<@NotNull @Valid SocInput> batteries) {}

    public record SocReading(UUID id, BigDecimal percent, Instant measuredAt, String source, Instant validUntil) {}

    public record BatteryInput(UUID id, String serial, int slot, SocReading soc) {}

    public record PreflightBattery(
            UUID recordId,
            UUID ticketId,
            int attemptNo,
            int planVersion,
            UUID droneId,
            String droneName,
            UUID preflightCheckId,
            List<BatteryInput> batteries,
            List<String> issues) {}
}
