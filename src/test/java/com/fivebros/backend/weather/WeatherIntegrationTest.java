package com.fivebros.backend.weather;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

/** Open-Meteo được thay bằng một server giả trên máy, không gọi ra ngoài. */
class WeatherIntegrationTest extends ApiIntegrationTest {
    private static final String PATH = "/api/v1/weather/fields";
    private static final String HOURLY = """
            "hourly":{"time":[1798131600,1798135200],"temperature_2m":[25.5,null],"precipitation":[0.0,1.2],
            "precipitation_probability":[10,80],"wind_speed_10m":[1.5,2.5],"wind_gusts_10m":[3.0,6.5]}""";
    private static final String GOOD = """
            {"current":{"time":1798168500,"interval":900,"temperature_2m":30.0,"precipitation":0.05,
            "wind_speed_10m":3.61,"wind_gusts_10m":8.2},""" + HOURLY + "}";

    private static final HttpServer server = start();
    private static final List<String> asked = new CopyOnWriteArrayList<>();
    private static volatile int status;
    private static volatile String answer;

    @Autowired
    JdbcTemplate jdbc;

    private UserAccount customer;

    @DynamicPropertySource
    static void fakeOpenMeteo(DynamicPropertyRegistry registry) {
        registry.add(
                "app.weather.base-url",
                () -> "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    @BeforeEach
    void reset() {
        asked.clear();
        status = 200;
        answer = GOOD;
        customer = account("s4-customer", Role.CUSTOMER);
    }

    @AfterEach
    void clearFields() {
        jdbc.update("DELETE FROM public.fields");
    }

    @Test
    void theFourRolesSeeCurrentAndForecastWithoutAnyCustomerDetails() throws Exception {
        String field = field("Ruộng A", 10.001, 105.001);
        for (UserAccount user :
                List.of(account("s4-manager", Role.MANAGER), account("s4-expert", Role.EXPERT), operator, customer)) {
            String token = bearer(login(user));
            mvc.perform(get(PATH).header("Authorization", token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements").value(1))
                    .andExpect(jsonPath("$.items[0].id").value(field))
                    .andExpect(jsonPath("$.items[0].name").value("Ruộng A"))
                    .andExpect(jsonPath("$.items[0].hasLocation").value(true))
                    .andExpect(content().string(not(containsString("customer"))));
            weather(token, field, "")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.fieldName").value("Ruộng A"))
                    .andExpect(jsonPath("$.source").value("Open-Meteo"))
                    .andExpect(jsonPath("$.current.at").value("2026-12-25T03:15:00Z"))
                    .andExpect(jsonPath("$.current.windGustMps").value(8.2))
                    .andExpect(jsonPath("$.hours.length()").value(2))
                    .andExpect(jsonPath("$.hours[1].temperatureC").isEmpty())
                    .andExpect(jsonPath("$.hours[1].precipitationProbabilityPercent")
                            .value(80))
                    .andExpect(jsonPath("$.hours[1].windSpeedMps").value(2.5))
                    .andExpect(content().string(not(containsString("customer"))));
        }
        // Bốn người xem cùng một cánh đồng chỉ tốn một lượt gọi, với vị trí đã làm tròn.
        assertThat(asked).hasSize(1);
        assertThat(asked.getFirst())
                .contains("latitude=10.0&", "longitude=105.0&", "forecast_days=16", "wind_speed_unit=ms", "current=");
    }

    @Test
    void otherRolesAndOtherCustomersAreKeptOut() throws Exception {
        String field = field("Ruộng B", 10.1, 105.1);
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH + "/" + field)).andExpect(status().isUnauthorized());
        for (UserAccount user : List.of(admin, account("s4-technician", Role.TECHNICIAN))) {
            String token = bearer(login(user));
            mvc.perform(get(PATH).header("Authorization", token)).andExpect(status().isForbidden());
            weather(token, field, "").andExpect(status().isForbidden());
        }
        String other = bearer(login(account("s4-other", Role.CUSTOMER)));
        mvc.perform(get(PATH).header("Authorization", other))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
        weather(other, field, "")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("FIELD_NOT_FOUND"));
        weather(bearer(login(operator)), UUID.randomUUID().toString(), "").andExpect(status().isNotFound());
        assertThat(asked).isEmpty();
    }

    @Test
    void pastDaysMustBeACompleteRangeWithinTheLastNinetyDays() throws Exception {
        String field = field("Ruộng C", 10.2, 105.2);
        String token = bearer(login(customer));
        LocalDate today = LocalDate.now(clock.withZone(WeatherService.ZONE));
        LocalDate yesterday = today.minusDays(1);
        for (String wrong : List.of(
                "?from=" + yesterday,
                "?to=" + yesterday,
                range(yesterday, yesterday.minusDays(1)),
                range(yesterday, today),
                range(today.minusDays(91), today.minusDays(80)),
                range(yesterday.minusDays(31), yesterday))) {
            weather(token, field, wrong)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_WEATHER_RANGE"));
        }
        weather(token, field, "?from=hom-qua&to=" + yesterday).andExpect(status().isBadRequest());
        assertThat(asked).isEmpty();

        answer = "{" + HOURLY + "}";
        weather(token, field, range(yesterday.minusDays(30), yesterday))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current").isEmpty())
                .andExpect(jsonPath("$.to").value(yesterday.toString()))
                .andExpect(jsonPath("$.hours.length()").value(2));
        assertThat(asked.getFirst())
                .contains("start_date=" + yesterday.minusDays(30), "end_date=" + yesterday)
                .doesNotContain("current=");
        weather(token, field, range(today.minusDays(90), today.minusDays(90))).andExpect(status().isOk());
    }

    @Test
    void aFieldThatIsNotOnTheMapIsReportedInsteadOfGuessed() throws Exception {
        String field = field("Ruộng D", null, null);
        String token = bearer(login(customer));
        mvc.perform(get(PATH).header("Authorization", token))
                .andExpect(jsonPath("$.items[0].hasLocation").value(false));
        weather(token, field, "")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FIELD_LOCATION_MISSING"));
        assertThat(asked).isEmpty();
    }

    @Test
    void theMiddleOfTheBoundaryIsUsedWhenThereIsOne() throws Exception {
        String manager = bearer(login(account("s4-drawer", Role.MANAGER)));
        var ring =
                List.of(List.of(106.70, 10.80), List.of(106.74, 10.80), List.of(106.74, 10.84), List.of(106.70, 10.84));
        String field = create(
                manager,
                Map.of("name", "Ruộng E", "boundary", Map.of("type", "Polygon", "coordinates", List.of(ring))));
        weather(manager, field, "").andExpect(status().isOk());
        assertThat(asked.getFirst()).contains("latitude=10.82&", "longitude=106.72&");
    }

    @Test
    void aBrokenWeatherServiceIsAClearErrorAndIsNotRemembered() throws Exception {
        String field = field("Ruộng F", 10.3, 105.3);
        String token = bearer(login(customer));
        status = 500;
        weather(token, field, "")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("WEATHER_UNAVAILABLE"));
        status = 200;
        for (String wrong : List.of(
                "{}",
                "not json",
                "{" + HOURLY + "}",
                GOOD.replace("[1.5,2.5]", "[1.5]"),
                "{\"current\":{\"time\":1},\"hourly\":{\"time\":[]}}")) {
            answer = wrong;
            weather(token, field, "").andExpect(status().isServiceUnavailable());
        }
        answer = GOOD;
        weather(token, field, "").andExpect(status().isOk());
    }

    private ResultActions weather(String token, String field, String query) throws Exception {
        return mvc.perform(get(PATH + "/" + field + query).header("Authorization", token));
    }

    private static String range(LocalDate from, LocalDate to) {
        return "?from=" + from + "&to=" + to;
    }

    private String field(String name, Double latitude, Double longitude) throws Exception {
        var field = new HashMap<String, Object>(Map.of("name", name, "declaredArea", 1.5, "areaUnit", "HA"));
        field.put("referenceLatitude", latitude);
        field.put("referenceLongitude", longitude);
        return create(bearer(login(account("s4-creator", Role.MANAGER))), field);
    }

    private String create(String manager, Map<String, Object> field) throws Exception {
        String created = mvc.perform(post("/api/v1/fields")
                        .header("Authorization", manager)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of(
                                "customerId", customer.getId(), "reason", "Dữ liệu thử thời tiết", "field", field))))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return read(created).get("field").get("id").asString();
    }

    private UserAccount account(String name, Role role) {
        return users.saveAndFlush(new UserAccount(
                name + "@example.test", name, passwords.encode(PASSWORD), Set.of(role), clock.instant()));
    }

    private static HttpServer start() {
        try {
            var started = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            started.createContext("/v1/forecast", WeatherIntegrationTest::reply);
            started.start();
            return started;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void reply(HttpExchange exchange) throws IOException {
        asked.add(exchange.getRequestURI().getRawQuery());
        byte[] body = answer.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
