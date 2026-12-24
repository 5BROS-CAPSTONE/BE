package com.fivebros.backend.mission.dto;

import java.util.List;
import java.util.Set;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import com.fivebros.backend.mission.DepartureMode;
import com.fivebros.backend.mission.RequiredField;

public record UpdateMissionTypeRequest(
        @NotBlank @Size(max = 120) String name,
        @Size(max = 500) String description,
        @NotNull Set<@NotNull RequiredField> requiredFields,
        @NotEmpty Set<@NotNull DepartureMode> departureModes,
        @NotNull DepartureMode defaultDepartureMode,
        @NotNull @Size(max = 20) List<@NotNull @Valid OperatingParameter> operatingParameters,
        @NotBlank @Size(max = 300) String reason,
        @NotNull @PositiveOrZero Long version)
        implements MissionTypeDetails {}
