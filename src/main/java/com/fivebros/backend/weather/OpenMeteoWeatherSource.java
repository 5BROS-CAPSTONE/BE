package com.fivebros.backend.weather;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;

import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.weather.WeatherDtos.CurrentWeather;
import com.fivebros.backend.weather.WeatherDtos.HourlyWeather;

/** Open-Meteo, bản miễn phí: không cần khoá, chỉ dùng phi thương mại và phải ghi nguồn trên màn hình. */
@Component
class OpenMeteoWeatherSource implements WeatherSource {
    private static final Logger log = LoggerFactory.getLogger(OpenMeteoWeatherSource.class);
    private static final String CURRENT = "temperature_2m,precipitation,wind_speed_10m,wind_gusts_10m";
    private static final String HOURLY = CURRENT + ",precipitation_probability";

    private final RestClient http;
    private final Clock clock;

    OpenMeteoWeatherSource(@Value("${app.weather.base-url:https://api.open-meteo.com}") String baseUrl, Clock clock) {
        var requests = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        requests.setReadTimeout(Duration.ofSeconds(10));
        this.http =
                RestClient.builder().requestFactory(requests).baseUrl(baseUrl).build();
        this.clock = clock;
    }

    @Override
    public String name() {
        return "Open-Meteo";
    }

    @Override
    public Report upcoming(Position position, int days) {
        return fetch(position, uri -> uri.queryParam("current", CURRENT).queryParam("forecast_days", days), true);
    }

    @Override
    public Report past(Position position, LocalDate from, LocalDate to) {
        return fetch(position, uri -> uri.queryParam("start_date", from).queryParam("end_date", to), false);
    }

    private Report fetch(Position position, UnaryOperator<UriBuilder> period, boolean withCurrent) {
        Answer answer;
        try {
            answer = http.get()
                    .uri(uri -> period.apply(uri.path("/v1/forecast")
                                    .queryParam("latitude", position.latitude())
                                    .queryParam("longitude", position.longitude())
                                    .queryParam("hourly", HOURLY)
                                    .queryParam("wind_speed_unit", "ms")
                                    .queryParam("timeformat", "unixtime")
                                    .queryParam("timezone", WeatherService.ZONE.getId()))
                            .build())
                    .retrieve()
                    .body(Answer.class);
        } catch (RestClientException e) {
            log.warn("Open-Meteo request failed: {}", e.getMessage());
            throw unavailable();
        }
        if (answer == null || answer.hourly() == null || !answer.hourly().complete()) throw unavailable();
        if (withCurrent && answer.current() == null) throw unavailable();
        return new Report(
                clock.instant(),
                withCurrent ? answer.current().toWeather() : null,
                answer.hourly().toWeather());
    }

    private static ApiException unavailable() {
        return new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "WEATHER_UNAVAILABLE", "The weather service did not answer");
    }

    private record Answer(Current current, Hourly hourly) {}

    private record Current(
            long time,
            @JsonProperty("temperature_2m") Double temperature,
            Double precipitation,
            @JsonProperty("wind_speed_10m") Double wind,
            @JsonProperty("wind_gusts_10m") Double gust) {
        CurrentWeather toWeather() {
            return new CurrentWeather(Instant.ofEpochSecond(time), temperature, precipitation, wind, gust);
        }
    }

    private record Hourly(
            List<Long> time,
            @JsonProperty("temperature_2m") List<Double> temperature,
            List<Double> precipitation,
            @JsonProperty("precipitation_probability") List<Integer> probability,
            @JsonProperty("wind_speed_10m") List<Double> wind,
            @JsonProperty("wind_gusts_10m") List<Double> gust) {
        /** Các cột phải dài bằng nhau, nếu không số của giờ này sẽ bị gán sang giờ khác. */
        boolean complete() {
            if (time == null || time.isEmpty()) return false;
            for (List<?> column : new List<?>[] {temperature, precipitation, probability, wind, gust}) {
                if (column == null || column.size() != time.size()) return false;
            }
            return true;
        }

        List<HourlyWeather> toWeather() {
            var hours = new ArrayList<HourlyWeather>(time.size());
            for (int i = 0; i < time.size(); i++) {
                hours.add(new HourlyWeather(
                        Instant.ofEpochSecond(time.get(i)),
                        temperature.get(i),
                        precipitation.get(i),
                        probability.get(i),
                        wind.get(i),
                        gust.get(i)));
            }
            return List.copyOf(hours);
        }
    }
}
