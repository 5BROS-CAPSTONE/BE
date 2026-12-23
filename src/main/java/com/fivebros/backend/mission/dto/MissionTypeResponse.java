package com.fivebros.backend.mission.dto;

import java.util.List;
import java.util.UUID;

import com.fivebros.backend.mission.DepartureMode;

public record MissionTypeResponse(
        UUID id,
        String code,
        String name,
        String description,
        List<String> requiredFields,
        List<DepartureMode> departureModes,
        DepartureMode defaultDepartureMode,
        List<OperatingParameter> operatingParameters,
        List<String> capabilities,
        boolean active,
        Long version) {}
