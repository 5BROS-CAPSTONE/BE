package com.fivebros.backend.weather;

import java.time.LocalDate;
import java.util.UUID;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.weather.WeatherDtos.FieldWeather;
import com.fivebros.backend.weather.WeatherDtos.WeatherField;

@RestController
@RequestMapping("/api/v1/weather/fields")
@Validated
@Tag(name = "Weather", description = "S4 weather by field, read only")
public class WeatherController {
    private static final String CAN_VIEW = "hasAuthority('weather:read') or hasRole('CUSTOMER')";

    private final WeatherService weather;

    public WeatherController(WeatherService weather) {
        this.weather = weather;
    }

    @GetMapping
    @PreAuthorize(CAN_VIEW)
    @Operation(summary = "List active fields to pick from; a customer only sees their own")
    public PageResponse<WeatherField> fields(
            @RequestParam(defaultValue = "") @Size(max = 160) String search,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            Authentication user) {
        return weather.fields(owner(user), search, page, size);
    }

    @GetMapping("/{fieldId}")
    @PreAuthorize(CAN_VIEW)
    @Operation(
            summary = "Weather of one field",
            description = "Without dates: current conditions and the 16-day hourly forecast. "
                    + "With from and to (Vietnam dates): past hours, at most 31 days within the last 90. "
                    + "409 FIELD_LOCATION_MISSING when the field is not on the map, "
                    + "503 WEATHER_UNAVAILABLE when Open-Meteo does not answer.")
    public FieldWeather weather(
            @PathVariable UUID fieldId,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate to,
            Authentication user) {
        return weather.weather(owner(user), fieldId, from, to);
    }

    /** Ai không có weather:read thì chỉ có thể là khách hàng, và bị giới hạn vào cánh đồng của chính họ. */
    private static UUID owner(Authentication user) {
        boolean staff =
                user.getAuthorities().stream().anyMatch(granted -> "weather:read".equals(granted.getAuthority()));
        return staff ? null : UUID.fromString(user.getName());
    }
}
