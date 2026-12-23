package com.fivebros.backend.mission.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public record ChangeMissionTypeStatusRequest(
        @NotNull Boolean active,
        @NotBlank @Size(max = 300) String reason,
        @NotNull @PositiveOrZero Long version) {}
