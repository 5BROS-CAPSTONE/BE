package com.fivebros.backend.weather;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

public final class WeatherDtos {
    private WeatherDtos() {}

    @Schema(description = "Cánh đồng để chọn xem thời tiết; cố ý không có thông tin khách hàng.")
    public record WeatherField(UUID id, String name, BigDecimal areaHa, boolean hasLocation) {}

    @Schema(description = "Trường null là nguồn không có số đó, không phải bằng 0.")
    public record CurrentWeather(
            Instant at, Double temperatureC, Double precipitationMm, Double windSpeedMps, Double windGustMps) {}

    @Schema(description = "Mưa là lượng của một giờ trước mốc at; các số còn lại là tại mốc at.")
    public record HourlyWeather(
            Instant at,
            Double temperatureC,
            Double precipitationMm,
            Integer precipitationProbabilityPercent,
            Double windSpeedMps,
            Double windGustMps) {}

    @Schema(description = "Số tính từ mô hình cho khu vực quanh cánh đồng, không phải số đo tại ruộng.")
    public record FieldWeather(
            UUID fieldId,
            String fieldName,
            String source,
            Instant fetchedAt,
            LocalDate from,
            LocalDate to,
            @Schema(description = "Chỉ có khi xem dự báo") CurrentWeather current,
            List<HourlyWeather> hours) {}
}
