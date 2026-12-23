package com.fivebros.backend.flight;

import java.util.UUID;

import jakarta.validation.Valid;

import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import com.fivebros.backend.flight.dto.PreflightBatteryDtos.PreflightBattery;
import com.fivebros.backend.flight.dto.PreflightBatteryDtos.SaveSoc;

@RestController
@RequestMapping("/api/v1/records/{id}/preflight/battery")
@PreAuthorize("hasRole('OPERATOR')")
@Tag(name = "Preflight batteries", description = "Required per-battery SoC inputs for C5.2")
public class PreflightBatteryController {
    private final PreflightBatteryService service;

    public PreflightBatteryController(PreflightBatteryService service) {
        this.service = service;
    }

    @GetMapping
    public PreflightBattery get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return service.get(id, UUID.fromString(jwt.getSubject()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PreflightBattery save(
            @PathVariable UUID id, @Valid @RequestBody SaveSoc request, @AuthenticationPrincipal Jwt jwt) {
        return service.save(id, UUID.fromString(jwt.getSubject()), request);
    }
}
