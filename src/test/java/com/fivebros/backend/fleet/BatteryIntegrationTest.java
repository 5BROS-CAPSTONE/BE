package com.fivebros.backend.fleet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class BatteryIntegrationTest extends ApiIntegrationTest {
    private final UUID batteryTestConfigId = UUID.randomUUID();

    @Autowired
    FleetService fleet;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DroneRepository drones;

    @Autowired
    UavProfileRepository profiles;

    @AfterEach
    void clearBatteryFixtures() {
        jdbc.update("DELETE FROM operating_config_versions WHERE id = ?", batteryTestConfigId);
        jdbc.update("DELETE FROM battery_readings");
        jdbc.update("DELETE FROM drone_battery_installations");
        jdbc.update("DELETE FROM batteries");
        jdbc.update("DELETE FROM drone_status_events");
        drones.deleteAllInBatch();
        jdbc.update("UPDATE uav_profiles SET current_version_id = NULL");
        profiles.deleteAll();
    }

    @Test
    void technicianRegistersAnInitialSohReadsHistoryEditsAndRetires() throws Exception {
        String token = technicianToken();
        UUID original = profile("S2 Original", 1);
        UUID updated = profile("S2 Updated", 1);
        LocalDate measuredOn = today().minusDays(2);
        String date = measuredOn.toString();
        String path = "/api/v1/batteries";
        Timestamp activatedAt = Timestamp.from(clock.instant().minusSeconds(1));
        jdbc.update("""
                INSERT INTO operating_config_versions (id, version_no, weather_ttl_minutes, soc_ttl_minutes,
                    soh_max_age_days, operating_parameters, created_by, created_at, activated_at)
                VALUES (?, 1, 60, 60, 1, '{}', ?, ?, ?)
                """, batteryTestConfigId, admin.getId(), activatedAt, activatedAt);

        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body(create("PIN-01", original, date))))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", bearer(login(operator)))).andExpect(status().isForbidden());
        request(
                        post(path),
                        token,
                        create("PIN-01", original, today().plusDays(1).toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BATTERY_DATE_IN_FUTURE"));
        request(
                        post(path),
                        token,
                        Map.of(
                                "serial",
                                "PIN-01",
                                "uavProfileId",
                                original,
                                "nominalCapacityAh",
                                15,
                                "measuredOn",
                                date))
                .andExpect(status().isBadRequest());

        var created = read(request(post(path), token, create("  PIN-01  ", original, date))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.serial").value("PIN-01"))
                .andExpect(jsonPath("$.status").value("UNASSIGNED"))
                .andReturn()
                .getResponse()
                .getContentAsString());
        UUID batteryId = UUID.fromString(created.get("id").asString());
        String detail = path + "/" + batteryId;
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM battery_readings WHERE battery_id = ?", Long.class, batteryId))
                .isEqualTo(1L);
        request(post(path), token, create("PIN-01", original, date))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BATTERY_SERIAL_EXISTS"));
        mvc.perform(get(detail).header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.battery.createdAt").isNotEmpty())
                .andExpect(jsonPath("$.battery.createdByName").isNotEmpty())
                .andExpect(jsonPath("$.battery.createdBy").isNotEmpty())
                .andExpect(jsonPath("$.battery.firstUsedOn").value(today().toString()))
                .andExpect(jsonPath("$.battery.sohPercent").value(86.75))
                .andExpect(jsonPath("$.sohHistory[0].measuredByName").isNotEmpty())
                .andExpect(jsonPath("$.sohHistory[0].source").value("INITIAL"))
                .andExpect(jsonPath("$.sohHistory[0].measuredAt")
                        .value(measuredOn
                                .atStartOfDay(ZoneId.of("Asia/Ho_Chi_Minh"))
                                .toInstant()
                                .toString()));
        mvc.perform(get(path)
                        .header("Authorization", token)
                        .param("uavProfileId", original.toString())
                        .param("status", "UNASSIGNED")
                        .param("search", "pin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].sohExpired").value(true))
                .andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get(path).header("Authorization", token).param("status", "INSTALLED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));

        request(
                        put(detail),
                        token,
                        Map.of("serial", "PIN-01-NEW", "uavProfileId", updated, "nominalCapacityAh", 16, "version", 0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.uavProfileId").value(updated.toString()))
                .andExpect(jsonPath("$.version").value(1));
        request(post(detail + "/retire"), token, Map.of("version", 0))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        request(post(detail + "/retire"), token, Map.of("version", 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deactivatedAt").isNotEmpty())
                .andExpect(jsonPath("$.status").value("RETIRED"));
        request(
                        put(detail),
                        token,
                        Map.of("serial", "PIN-01-NEW", "uavProfileId", updated, "nominalCapacityAh", 16, "version", 2))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BATTERY_RETIRED"));
        mvc.perform(get(detail).header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sohHistory.length()").value(1));
    }

    @Test
    void installsAtomicallyAndSupportsTheS1AvailabilityAndSafeReplacementFlow() throws Exception {
        String token = technicianToken();
        String operatorToken = bearer(login(operator));
        UUID compatible = profile("S2 Compatible", 2);
        UUID incompatible = profile("S2 Incompatible", 1);
        var drone = fleet.createDrone(admin.getId(), new DroneRequest("S2-DRONE", "Drone S2", compatible, null));
        String dronePath = "/api/v1/drones/" + drone.id();
        String set = dronePath + "/batteries";
        String a = createBattery(token, "S2-A", compatible);
        String b = createBattery(token, "S2-B", compatible);
        String c = createBattery(token, "S2-C", compatible);
        String wrong = createBattery(token, "S2-WRONG", incompatible);
        request(post(set), operatorToken, assignments(a, b)).andExpect(status().isForbidden());
        request(post(set), token, Map.of("assignments", List.of())).andExpect(status().isBadRequest());
        request(post(set), token, assignments(a, wrong))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BATTERY_PROFILE_MISMATCH"));
        mvc.perform(get(set).header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.installedBatteries.length()").value(0));

        request(post(set), token, assignments(a, b))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.requiredCount").value(2))
                .andExpect(jsonPath("$.installedBatteries.length()").value(2));
        request(post(set), token, Map.of("assignments", List.of(Map.of("batteryId", c, "slot", 1))))
                .andExpect(status().isConflict());
        String detailA = "/api/v1/batteries/" + a;
        request(post(detailA + "/retire"), token, Map.of("version", 0)).andExpect(status().isConflict());
        request(
                        put(detailA),
                        token,
                        Map.of("serial", "S2-A", "uavProfileId", incompatible, "nominalCapacityAh", 15, "version", 0))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BATTERY_INSTALLED"));

        mvc.perform(get(dronePath).header("Authorization", token))
                .andExpect(jsonPath("$.status").value("UNAVAILABLE"));
        request(post(dronePath + "/available"), token, Map.of("version", 0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AVAILABLE"));
        mvc.perform(delete(set + "/" + a).header("Authorization", token)).andExpect(status().isConflict());
        request(put(set + "/" + a), token, Map.of("batteryId", b))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BATTERY_INSTALLED"));
        request(put(set + "/" + a), token, Map.of("batteryId", c, "reason", "Planned replacement"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.installedBatteries[0].id").value(c))
                .andExpect(jsonPath("$.installedBatteries[0].slot").value(1));
        mvc.perform(get(detailA).header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.battery.status").value("UNASSIGNED"))
                .andExpect(jsonPath("$.installationHistory[0].installedByName").isNotEmpty())
                .andExpect(jsonPath("$.installationHistory[0].removedByName").isNotEmpty())
                .andExpect(jsonPath("$.installationHistory[0].removedAt").isNotEmpty());
        mvc.perform(get(dronePath).header("Authorization", token))
                .andExpect(jsonPath("$.status").value("AVAILABLE"));

        request(post(dronePath + "/unavailable"), token, Map.of("version", 1, "reason", "Await replacement"))
                .andExpect(status().isOk());
        mvc.perform(delete(set + "/" + c).header("Authorization", token).param("reason", "Removed for storage"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.installedBatteries.length()").value(1));
        request(post(dronePath + "/available"), token, Map.of("version", 2))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DRONE_BATTERIES_INCOMPLETE"));
    }

    private UUID profile(String name, int count) {
        var specs = new ProfileSpecifications(
                BigDecimal.valueOf(25),
                BigDecimal.valueOf(52),
                BigDecimal.valueOf(20),
                BigDecimal.valueOf(15),
                null,
                BigDecimal.valueOf(6),
                BigDecimal.ZERO,
                BigDecimal.valueOf(45),
                BigDecimal.TEN,
                BigDecimal.valueOf(14),
                null,
                null,
                count);
        return fleet.createProfile(
                        admin.getId(),
                        new UavProfileRequest(
                                "DJI", name, specs, List.of("SPRAYING"), null, null, null, null, null, null, null))
                .id();
    }

    private String technicianToken() throws Exception {
        return bearer(login(users.saveAndFlush(new UserAccount(
                "technician@s2.test",
                "Technician",
                admin.getPasswordHash(),
                Set.of(Role.TECHNICIAN),
                clock.instant()))));
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Ho_Chi_Minh"));
    }

    private ResultActions request(MockHttpServletRequestBuilder builder, String token, Object payload)
            throws Exception {
        return mvc.perform(builder.header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(payload)));
    }

    private Map<String, Object> create(String serial, UUID profile, String date) {
        return Map.of(
                "serial",
                serial,
                "uavProfileId",
                profile,
                "nominalCapacityAh",
                15,
                "initialSohPercent",
                86.75,
                "measuredOn",
                date);
    }

    private Map<String, Object> assignments(String first, String second) {
        return Map.of(
                "assignments", List.of(Map.of("batteryId", first, "slot", 1), Map.of("batteryId", second, "slot", 2)));
    }

    private String createBattery(String token, String serial, UUID profile) throws Exception {
        JsonNode battery = read(request(post("/api/v1/batteries"), token, create(serial, profile, today().toString()))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString());
        return battery.get("id").asString();
    }
}
