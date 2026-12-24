package com.fivebros.backend.mission.dto;

import java.util.Set;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** Mã năng lực cùng dạng với UAV Profile, vì hai bên được so với nhau khi lọc drone. */
public record UpdateCapabilitiesRequest(
        @NotNull @Size(max = 20)
        Set<@NotNull @Size(max = 64) @Pattern(regexp = "[A-Za-z][A-Za-z0-9_:-]*") String> capabilities,

        @NotBlank @Size(max = 300) String reason,
        @NotNull @PositiveOrZero Long version) {}
