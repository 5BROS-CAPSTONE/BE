package com.fivebros.backend.weather;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import com.fivebros.backend.weather.WeatherDtos.CurrentWeather;
import com.fivebros.backend.weather.WeatherDtos.HourlyWeather;

/** Nơi cung cấp thời tiết. Đổi nhà cung cấp thì viết một bản khác, phần còn lại giữ nguyên. */
interface WeatherSource {
    String name();

    /** Hiện tại và dự báo theo giờ, tính từ 00:00 hôm nay. */
    Report upcoming(Position position, int days);

    /** Theo giờ của các ngày đã qua, gồm cả hai ngày đầu và cuối. */
    Report past(Position position, LocalDate from, LocalDate to);

    record Position(double latitude, double longitude) {}

    record Report(Instant fetchedAt, CurrentWeather current, List<HourlyWeather> hours) {}
}
