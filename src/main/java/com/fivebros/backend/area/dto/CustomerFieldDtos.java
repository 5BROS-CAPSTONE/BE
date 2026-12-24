package com.fivebros.backend.area.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import com.fivebros.backend.planning.FleetPlanImpact.PlannedFlight;

public final class CustomerFieldDtos {
    private CustomerFieldDtos() {}

    public record CreateCustomerField(
            @NotNull UUID customerId,
            @NotBlank @Size(max = 2000) String reason,
            @Size(max = 2000) String address,
            @Valid @NotNull CreateFieldRequest field) {}

    public record DeactivateField(
            @NotNull @PositiveOrZero Long version,
            @NotBlank @Size(max = 2000) String reason) {}

    public record CustomerField(
            UUID customerId,
            String address,
            String status,
            Instant deactivatedAt,
            UUID deactivatedBy,
            FieldResponse field) {}

    public record DeactivationImpact(boolean inFlight, List<PlannedFlight> affectedFlights) {}
}
