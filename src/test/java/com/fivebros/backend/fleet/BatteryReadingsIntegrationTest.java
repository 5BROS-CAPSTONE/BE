package com.fivebros.backend.fleet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class BatteryReadingsIntegrationTest extends ApiIntegrationTest {
    private static final String BATTERY_PATH = "/api/v1/batteries";

    @Autowired
    FleetService fleet;

    @Autowired
    BatterySohService soh;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PlatformTransactionManager transactions;

    private TransactionStatus fixtures;

    @BeforeEach
    void startFixtureTransaction() {
        fixtures = transactions.getTransaction(new DefaultTransactionDefinition());
    }

    @AfterEach
    void rollbackFixtures() {
        if (fixtures != null) transactions.rollback(fixtures);
    }

    @Test
    void technicianAppendsManualSohAndQueriesHistoryAndEffectiveDate() throws Exception {
        String token = technician();
        UUID profile = profile();
        LocalDate today = today();
        UUID battery = battery(token, profile, today.minusDays(2));
        String path = BATTERY_PATH + "/" + battery;

        mvc.perform(get(path + "/soh-history")).andExpect(status().isUnauthorized());
        mvc.perform(get(path + "/soh-history").header("Authorization", bearer(login(operator))))
                .andExpect(status().isForbidden());
        json(post(path + "/soh"), token, Map.of("percent", 50, "measuredOn", today.plusDays(1)))
                .andExpect(status().isBadRequest());
        json(post(path + "/soh"), token, Map.of("percent", 80, "measuredOn", today))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reading.source").value("MANUAL"))
                .andExpect(jsonPath("$.effectiveSohChanged").value(true));
        json(post(path + "/soh"), token, Map.of("percent", 75, "measuredOn", today.minusDays(1)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.effectiveSohChanged").value(false));
        mvc.perform(get(path + "/soh-history").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].percent").value(80))
                .andExpect(jsonPath("$[1].percent").value(75))
                .andExpect(jsonPath("$[2].percent").value(85));

        Instant at =
                today.minusDays(1).atStartOfDay(BatterySohService.BUSINESS_ZONE).toInstant();
        assertThat(soh.effectiveSoh(battery, at).orElseThrow().reading().percent())
                .isEqualByComparingTo("75");
        assertThat(soh.effectiveSoh(battery, at.minusSeconds(1))
                        .orElseThrow()
                        .reading()
                        .percent())
                .isEqualByComparingTo("85");
        assertThat(soh.effectiveSoh(battery, at.minusSeconds(172800))).isEmpty();
    }

    @Test
    void importsCsvAndXlsxAndRejectsTheWholeBatchWhenAnyRowIsInvalid() throws Exception {
        String token = technician();
        LocalDate today = today();
        UUID battery = battery(token, profile(), today.minusDays(3));
        String csv = BatterySohImportFile.HEADER + "\nSOH-TEST,90," + today + "\nUNKNOWN,80," + today
                + "\nSOH-TEST,101," + today;
        upload(token, "soh.csv", csv.getBytes(StandardCharsets.UTF_8))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.savedRows").value(0))
                .andExpect(jsonPath("$.errors.length()").value(2))
                .andExpect(jsonPath("$.errors[0].row").value(3))
                .andExpect(jsonPath("$.errors[1].row").value(4));
        assertThat(countReadings(battery)).isEqualTo(1);

        mvc.perform(get(BATTERY_PATH + "/soh/template").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(content().string(BatterySohImportFile.HEADER + "\r\n"));
        String csvValid = BatterySohImportFile.HEADER + "\n\"SOH-TEST\",\"89,5\"," + today.minusDays(1);
        upload(token, "soh.csv", csvValid.getBytes(StandardCharsets.UTF_8))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.savedRows").value(1));

        try (var book = new XSSFWorkbook();
                var out = new ByteArrayOutputStream()) {
            var sheet = book.createSheet();
            var header = sheet.createRow(0);
            String[] columns = BatterySohImportFile.HEADER.split(",");
            for (int i = 0; i < columns.length; i++) header.createCell(i).setCellValue(columns[i]);
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("SOH-TEST");
            var percent = row.createCell(1);
            var percentStyle = book.createCellStyle();
            percentStyle.setDataFormat(book.createDataFormat().getFormat("0.00%"));
            percent.setCellStyle(percentStyle);
            percent.setCellValue(0.9235);
            var date = row.createCell(2);
            var dateStyle = book.createCellStyle();
            dateStyle.setDataFormat(book.createDataFormat().getFormat("yyyy-mm-dd"));
            date.setCellStyle(dateStyle);
            date.setCellValue(today);
            book.write(out);
            upload(token, "soh.xlsx", out.toByteArray())
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.totalRows").value(1))
                    .andExpect(jsonPath("$.batchId").isNotEmpty());
        }
        assertThat(countReadings(battery)).isEqualTo(3);
        assertThat(soh.effectiveSoh(battery, clock.instant())
                        .orElseThrow()
                        .reading()
                        .percent())
                .isEqualByComparingTo("92.35");
        assertThat(jdbc.queryForList("""
                SELECT source_row_number FROM battery_readings
                WHERE battery_id = ? AND import_batch_id IS NOT NULL AND source_kind = 'FILE_IMPORT'
                """, Integer.class, battery)).containsExactly(2, 2);
    }

    @Test
    void updatesOnlyAffectedAssessmentsAndRecordsActualSocForTheAssignedPreflightOperator() throws Exception {
        String technician = technician();
        String pilot = bearer(login(operator));
        UUID profile = profile();
        UUID battery = battery(technician, profile, today().minusDays(1));
        UUID drone = fleet.createDrone(admin.getId(), new DroneRequest("SOC-DRONE", "SOC Drone", profile, null))
                .id();
        json(
                        post("/api/v1/drones/" + drone + "/batteries"),
                        technician,
                        Map.of("assignments", List.of(Map.of("batteryId", battery, "slot", 1))))
                .andExpect(status().isOk());
        json(post("/api/v1/drones/" + drone + "/available"), technician, Map.of("version", 0))
                .andExpect(status().isOk());
        Flight flight = flight(profile, drone, battery);
        String path = "/api/v1/records/" + flight.record() + "/preflight/battery";
        String addSoh = BATTERY_PATH + "/" + battery + "/soh";

        json(post(addSoh), technician, Map.of("percent", 70, "measuredOn", today().minusDays(3)))
                .andExpect(status().isCreated());
        assertThat(assessment(flight)).isEqualTo("VALID");
        json(post(addSoh), technician, Map.of("percent", 82, "measuredOn", today()))
                .andExpect(status().isCreated());
        assertThat(assessment(flight)).isEqualTo("STALE");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM battery_reservations WHERE record_id = ? AND released_at IS NULL
                """, Long.class, flight.record())).isEqualTo(1L);

        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", technician)).andExpect(status().isForbidden());
        var other = users.saveAndFlush(new UserAccount(
                "other-operator@example.test",
                "Other Operator",
                admin.getPasswordHash(),
                Set.of(Role.OPERATOR),
                clock.instant()));
        mvc.perform(get(path).header("Authorization", bearer(login(other)))).andExpect(status().isForbidden());
        mvc.perform(get(path).header("Authorization", pilot))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.batteries[0].id").value(battery.toString()))
                .andExpect(jsonPath("$.issues[0]").value("PREFLIGHT_SOC_MISSING"));

        Instant now = clock.instant();
        json(post(path), pilot, submission(2, battery, now.minusSeconds(30), 71))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PREFLIGHT_PLAN_CHANGED"));
        json(post(path), pilot, submission(1, UUID.randomUUID(), now.minusSeconds(30), 71))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PREFLIGHT_BATTERY_SET_MISMATCH"));
        json(post(path), pilot, submission(1, battery, now.minusSeconds(3600), 71))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PREFLIGHT_SOC_EXPIRED"));
        json(post(path), pilot, submission(1, battery, now.minusSeconds(30), 101))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM preflight_checks WHERE record_id = ?", Long.class, flight.record()))
                .isZero();

        json(post(path), pilot, submission(1, battery, now.minusSeconds(30), 71))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.batteries[0].soc.percent").value(71))
                .andExpect(jsonPath("$.batteries[0].soc.source").value("MANUAL"))
                .andExpect(jsonPath("$.issues").isEmpty());
        mvc.perform(get(path).header("Authorization", pilot))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.batteries[0].soc.percent").value(71));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM preflight_checks p JOIN preflight_battery_checks b
                ON b.preflight_check_id = p.id JOIN battery_readings r ON r.id = b.soc_reading_id
                WHERE p.record_id = ? AND p.plan_version = 1 AND p.outcome = 'HOLD' AND p.assessment_id IS NULL
                  AND r.measured_by = ? AND r.battery_id = ? AND b.soh_reading_id IS NOT NULL
                """, Long.class, flight.record(), operator.getId(), battery))
                .isEqualTo(1L);
    }

    private Flight flight(UUID profile, UUID drone, UUID battery) {
        UUID actor = admin.getId();
        UUID pilot = operator.getId();
        UUID ticket = UUID.randomUUID();
        UUID record = UUID.randomUUID();
        UUID config = UUID.randomUUID();
        UUID policy = UUID.randomUUID();
        UUID run = UUID.randomUUID();
        UUID time = UUID.randomUUID();
        UUID droneOption = UUID.randomUUID();
        UUID operatorOption = UUID.randomUUID();
        UUID assessment = UUID.randomUUID();
        UUID revision =
                jdbc.queryForObject("SELECT current_version_id FROM uav_profiles WHERE id = ?", UUID.class, profile);
        UUID installation = jdbc.queryForObject("""
                SELECT id FROM drone_battery_installations WHERE drone_id = ? AND battery_id = ? AND removed_at IS NULL
                """, UUID.class, drone, battery);
        var now = Timestamp.from(clock.instant().minusSeconds(1));
        var start = Timestamp.from(clock.instant().plusSeconds(3600));
        var end = Timestamp.from(clock.instant().plusSeconds(7200));
        jdbc.update("""
                INSERT INTO tickets (id, code, title, created_by, status, created_at, updated_at, ticket_type,
                    source, assigned_manager_id)
                VALUES (?, 'SOC-TEST', 'Preflight SoC test', ?, 'IN_PROGRESS', ?, ?, 'MISSION_REQUEST', 'INTERNAL', ?)
                """, ticket, actor, now, now, actor);
        jdbc.update("""
                INSERT INTO ticket_requirement_revisions
                    (ticket_id, revision_no, terms_snapshot, proposed_by, proposed_at, revision_status)
                VALUES (?, 1, '{}', ?, ?, 'APPLIED')
                """, ticket, actor, now);
        jdbc.update("""
                INSERT INTO flight_records (id, ticket_id, attempt_no, status, created_at, created_by)
                VALUES (?, ?, 1, 'PLANNED', ?, ?)
                """, record, ticket, now, actor);
        jdbc.update("""
                INSERT INTO operating_config_versions (id, version_no, weather_ttl_minutes, soc_ttl_minutes,
                    soh_max_age_days, operating_parameters, created_by, created_at, activated_at)
                VALUES (?, 901, 30, 30, 30, '{}', ?, ?, ?)
                """, config, actor, now, now);
        jdbc.update("""
                INSERT INTO safety_policy_versions (id, policy_code, version_no, threshold_profile, decision_mapping)
                VALUES (?, 'SOC_TEST', 1, '{}', '{}')
                """, policy);
        jdbc.update("""
                INSERT INTO planning_runs (id, ticket_id, requirement_revision_no, operating_config_id, requested_by,
                    target_date, departure_mode, takeoff_geojson, landing_geojson, status, created_at)
                VALUES (?, ?, 1, ?, ?, ?, 'ON_SITE', '{}', '{}', 'SELECTED', ?)
                """, run, ticket, config, actor, today(), now);
        jdbc.update("""
                INSERT INTO planning_time_options (id, planning_run_id, starts_at, ends_at, estimate_basis)
                VALUES (?, ?, ?, ?, '{}')
                """, time, run, start, end);
        jdbc.update("""
                INSERT INTO planning_drone_options (id, time_option_id, drone_id, is_available, evaluated_at)
                VALUES (?, ?, ?, true, ?)
                """, droneOption, time, drone, now);
        jdbc.update("""
                INSERT INTO planning_operator_options
                    (id, time_option_id, operator_id, is_eligible, is_available, evaluated_at)
                VALUES (?, ?, ?, true, true, ?)
                """, operatorOption, time, pilot, now);
        jdbc.update(
                """
                INSERT INTO flight_plan_versions (record_id, plan_version, ticket_id, requirement_revision_no,
                    drone_id, planned_by, save_request_id, planned_start_at, planned_end_at, departure_mode,
                    takeoff_geojson, landing_geojson, work_area_geojson, created_at, planning_run_id, time_option_id,
                    drone_option_id, operator_id, operator_option_id, resource_checked_at, resource_check_snapshot,
                    uav_profile_version_id)
                VALUES (?, 1, ?, 1, ?, ?, ?, ?, ?, 'ON_SITE', '{}', '{}', '{}', ?, ?, ?, ?, ?, ?, ?, '{}', ?)
                """,
                record,
                ticket,
                drone,
                actor,
                UUID.randomUUID(),
                start,
                end,
                now,
                run,
                time,
                droneOption,
                pilot,
                operatorOption,
                now,
                revision);
        jdbc.update("""
                INSERT INTO battery_reservations (id, record_id, plan_version, battery_id, reserved_window,
                    drone_id, battery_installation_id, reserved_at)
                VALUES (?, ?, 1, ?, tstzrange(?, ?), ?, ?, ?)
                """, UUID.randomUUID(), record, battery, start, end, drone, installation, now);
        jdbc.update("""
                INSERT INTO flight_assessments (id, record_id, plan_version, phase, state, result, input_snapshot,
                    created_at, operating_config_id, policy_version_id, trigger_kind, uav_profile_version_id)
                VALUES (?, ?, 1, 'PLANNING', 'VALID', 'FLY', '{}', ?, ?, ?, 'INITIAL', ?)
                """, assessment, record, now, config, policy, revision);
        return new Flight(record, assessment);
    }

    private String assessment(Flight flight) {
        return jdbc.queryForObject(
                "SELECT state FROM flight_assessments WHERE id = ?", String.class, flight.assessment());
    }

    private UUID profile() {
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
                1);
        return fleet.createProfile(
                        admin.getId(),
                        new UavProfileRequest(
                                "DJI",
                                "SoH test",
                                specs,
                                List.of("SPRAYING"),
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null))
                .id();
    }

    private UUID battery(String token, UUID profile, LocalDate date) throws Exception {
        String response = json(
                        post(BATTERY_PATH),
                        token,
                        Map.of(
                                "serial",
                                "SOH-TEST",
                                "uavProfileId",
                                profile,
                                "nominalCapacityAh",
                                15,
                                "initialSohPercent",
                                85,
                                "measuredOn",
                                date))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return UUID.fromString(read(response).get("id").asString());
    }

    private long countReadings(UUID battery) {
        return jdbc.queryForObject("SELECT count(*) FROM battery_readings WHERE battery_id = ?", Long.class, battery);
    }

    private String technician() throws Exception {
        return bearer(login(users.saveAndFlush(new UserAccount(
                "readings-technician@example.test",
                "Technician",
                admin.getPasswordHash(),
                Set.of(Role.TECHNICIAN),
                clock.instant()))));
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), BatterySohService.BUSINESS_ZONE);
    }

    private ResultActions json(MockHttpServletRequestBuilder request, String token, Object payload) throws Exception {
        return mvc.perform(request.header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(payload)));
    }

    private ResultActions upload(String token, String filename, byte[] bytes) throws Exception {
        return mvc.perform(multipart(BATTERY_PATH + "/soh/import")
                .file(new MockMultipartFile("file", filename, "application/octet-stream", bytes))
                .header("Authorization", token));
    }

    private Map<String, Object> submission(int version, UUID battery, Instant measuredAt, int percent) {
        return Map.of(
                "planVersion",
                version,
                "batteries",
                List.of(Map.of("batteryId", battery, "measuredAt", measuredAt, "socPercent", percent)));
    }

    private record Flight(UUID record, UUID assessment) {}
}
