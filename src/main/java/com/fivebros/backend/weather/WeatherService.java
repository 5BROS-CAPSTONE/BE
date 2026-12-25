package com.fivebros.backend.weather;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.fivebros.backend.area.AreaService;
import com.fivebros.backend.area.dto.FieldResponse;
import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.weather.WeatherDtos.FieldWeather;
import com.fivebros.backend.weather.WeatherDtos.WeatherField;
import com.fivebros.backend.weather.WeatherSource.Position;
import com.fivebros.backend.weather.WeatherSource.Report;

/** S4: xem thời tiết của cánh đồng. Chỉ đọc, chưa lưu vào environment_observations (việc đó thuộc ENV-05). */
@Service
public class WeatherService {
    static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    static final int FORECAST_DAYS = 16;
    static final int PAST_DAYS = 90;
    static final int MAX_RANGE_DAYS = 31;
    /** Open-Meteo cập nhật số hiện tại mỗi 15 phút, hỏi lại sớm hơn chỉ tốn lượt gọi miễn phí. */
    private static final Duration KEEP = Duration.ofMinutes(10);

    private static final int KEEP_AT_MOST = 500;

    private final AreaService areas;
    private final WeatherSource source;
    private final Clock clock;
    private final Map<Query, Report> recent = new ConcurrentHashMap<>();

    WeatherService(AreaService areas, WeatherSource source, Clock clock) {
        this.areas = areas;
        this.source = source;
        this.clock = clock;
    }

    /** {@code owner} là khách hàng đang xem; null khi là nhân viên, được xem mọi cánh đồng. */
    public PageResponse<WeatherField> fields(UUID owner, String search, int page, int size) {
        var found = areas.listCustomerFields(owner, true, search, page, size);
        List<WeatherField> items = found.items().stream()
                .map(item -> item.field())
                .map(field -> new WeatherField(field.id(), field.name(), field.areaHa(), position(field) != null))
                .toList();
        return new PageResponse<>(items, found.page(), found.size(), found.totalElements(), found.totalPages());
    }

    /** Không có ngày thì trả hiện tại và dự báo; có from và to thì trả các ngày đã qua. */
    public FieldWeather weather(UUID owner, UUID fieldId, LocalDate from, LocalDate to) {
        LocalDate today = LocalDate.now(clock.withZone(ZONE));
        boolean past = from != null || to != null;
        if (past) requirePastRange(from, to, today);
        FieldResponse field = areas.getCustomerField(fieldId, owner).field();
        Position position = position(field);
        if (position == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "FIELD_LOCATION_MISSING", "The field has no boundary or reference point");
        }
        LocalDate first = past ? from : today;
        LocalDate last = past ? to : today.plusDays(FORECAST_DAYS - 1L);
        Report report = recent(
                new Query(position, first, last, past),
                () -> past ? source.past(position, first, last) : source.upcoming(position, FORECAST_DAYS));
        return new FieldWeather(
                field.id(),
                field.name(),
                source.name(),
                report.fetchedAt(),
                first,
                last,
                report.current(),
                report.hours());
    }

    private static void requirePastRange(LocalDate from, LocalDate to, LocalDate today) {
        if (from == null
                || to == null
                || from.isAfter(to)
                || !to.isBefore(today)
                || from.isBefore(today.minusDays(PAST_DAYS))
                || from.plusDays(MAX_RANGE_DAYS).compareTo(to) <= 0) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_WEATHER_RANGE",
                    "Send both from and to, at most " + MAX_RANGE_DAYS + " past days within the last " + PAST_DAYS);
        }
    }

    private Report recent(Query query, Supplier<Report> fetch) {
        Instant oldest = clock.instant().minus(KEEP);
        Report kept = recent.get(query);
        if (kept != null && kept.fetchedAt().isAfter(oldest)) return kept;
        Report fresh = fetch.get();
        if (recent.size() >= KEEP_AT_MOST) {
            recent.values().removeIf(report -> !report.fetchedAt().isAfter(oldest));
            if (recent.size() >= KEEP_AT_MOST) recent.clear();
        }
        recent.put(query, fresh);
        return fresh;
    }

    /**
     * Điểm giữa ranh giới, không có thì lấy điểm đã ghim. Làm tròn 2 số lẻ (khoảng 1 km): đủ cho dự báo theo vùng, và
     * không gửi vị trí chính xác của ruộng ra ngoài.
     */
    static Position position(FieldResponse field) {
        if (field.boundary() != null) {
            var ring = field.boundary().coordinates().getFirst();
            var longitude = ring.stream().mapToDouble(List::getFirst).summaryStatistics();
            var latitude = ring.stream().mapToDouble(point -> point.get(1)).summaryStatistics();
            return rounded((latitude.getMin() + latitude.getMax()) / 2, (longitude.getMin() + longitude.getMax()) / 2);
        }
        return field.referenceLatitude() == null || field.referenceLongitude() == null
                ? null
                : rounded(field.referenceLatitude(), field.referenceLongitude());
    }

    private static Position rounded(double latitude, double longitude) {
        return new Position(Math.round(latitude * 100) / 100.0, Math.round(longitude * 100) / 100.0);
    }

    private record Query(Position position, LocalDate from, LocalDate to, boolean past) {}
}
