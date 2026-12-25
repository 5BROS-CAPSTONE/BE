package com.fivebros.backend.fleet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.planning.FleetPlanImpact;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class FleetPlanImpactIntegrationTest extends ApiIntegrationTest {
    @Autowired
    FleetService fleet;

    @Autowired
    FleetPlanImpact impact;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void profileRevisionPreservesHistoryAndRetirementReleasesAPlanEvenAfterAssessmentIsStale() {
        new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
            try {
                checkInvalidationAndRetirement();
            } catch (Exception exception) {
                throw new AssertionError(exception);
            } finally {
                transaction.setRollbackOnly();
            }
        });
    }

    private void checkInvalidationAndRetirement() throws Exception {
        UUID actor = admin.getId();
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
        var profile = fleet.createProfile(actor, profile(specs, null));
        var drone = fleet.createDrone(actor, new DroneRequest("DC1-001", "DC.1 drone", profile.id(), null));
        var fixture = plannedFlight(profile.id(), drone.id());
        String profilePath = "/api/v1/uav-profiles/" + profile.id();
        String token = bearer(login(admin));
        String technician = bearer(login(users.saveAndFlush(new UserAccount(
                "technician@impact.test",
                "Technician",
                admin.getPasswordHash(),
                Set.of(Role.TECHNICIAN),
                clock.instant()))));
        mvc.perform(get(profilePath + "/assessment-impact").header("Authorization", technician))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$[0].assessmentId").value(fixture.assessment().toString()));
        mvc.perform(put(profilePath)
                        .header("Authorization", technician)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(profile(specs, 0L))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versionNo").value(2));
        assertThat(jdbc.queryForObject("""
                SELECT state FROM flight_assessments WHERE id = ?
                """, String.class, fixture.assessment())).isEqualTo("STALE");
        assertThat(jdbc.queryForObject("""
                SELECT uav_profile_version_id FROM flight_assessments WHERE id = ?
                """, UUID.class, fixture.assessment())).isEqualTo(fixture.profileVersion());
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM drone_reservations WHERE record_id = ? AND released_at IS NULL
                """, Integer.class, fixture.record())).isEqualTo(1);

        mvc.perform(post("/api/v1/drones/" + drone.id() + "/retire")
                        .header("Authorization", technician)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("version", 0))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RETIRED"));
        assertThat(jdbc.queryForObject("""
                SELECT release_reason_code FROM drone_reservations WHERE record_id = ?
                """, String.class, fixture.record())).isEqualTo("DRONE_RETIRED");
        assertThat(jdbc.queryForObject("""
                SELECT release_reason_code FROM operator_reservations WHERE record_id = ?
                """, String.class, fixture.record())).isEqualTo("DRONE_RETIRED");
        assertThat(jdbc.queryForObject("""
                SELECT status FROM flight_records WHERE id = ?
                """, String.class, fixture.record())).isEqualTo("PLANNED");
        assertThat(jdbc.queryForList("""
                SELECT event_code FROM internal_notifications WHERE record_id = ? AND recipient_id = ?
                """, String.class, fixture.record(), actor))
                .containsExactlyInAnyOrder("ASSESSMENT_STALE", "DRONE_RELEASED");
        mvc.perform(get("/api/v1/internal-notifications").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2));
        mvc.perform(get("/api/v1/internal-notifications").header("Authorization", bearer(login(operator))))
                .andExpect(status().isForbidden());
    }

    @Test
    void cancellingATicketCancelsItsPlannedFlightsAndReturnsTheirResources() {
        new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
            try {
                checkTicketCancellation();
            } finally {
                transaction.setRollbackOnly();
            }
        });
    }

    private void checkTicketCancellation() {
        UUID actor = admin.getId();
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
        var profile = fleet.createProfile(actor, profile(specs, null));
        var drone = fleet.createDrone(actor, new DroneRequest("DC1-002", "Cancelled drone", profile.id(), null));
        UUID record = plannedFlight(profile.id(), drone.id()).record();
        UUID ticket = jdbc.queryForObject("SELECT ticket_id FROM flight_records WHERE id = ?", UUID.class, record);

        jdbc.update("UPDATE flight_records SET status = 'IN_FLIGHT' WHERE id = ?", record);
        assertThat(impact.cancelTicketFlights(ticket, "Withdrawn", actor, clock.instant()))
                .isFalse();
        assertThat(released(record)).isZero();

        jdbc.update("UPDATE flight_records SET status = 'PLANNED' WHERE id = ?", record);
        assertThat(impact.cancelTicketFlights(ticket, "Withdrawn", actor, clock.instant()))
                .isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM flight_records WHERE id = ?", String.class, record))
                .isEqualTo("CANCELLED");
        assertThat(released(record)).isEqualTo(2);
        assertThat(jdbc.queryForList(
                        "SELECT event_code FROM internal_notifications WHERE record_id = ? AND recipient_id = ?",
                        String.class,
                        record,
                        operator.getId()))
                .containsExactly("FLIGHT_CANCELLED");
    }

    private int released(UUID record) {
        return jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM drone_reservations WHERE record_id = ? AND released_at IS NOT NULL)
                     + (SELECT count(*) FROM operator_reservations WHERE record_id = ? AND released_at IS NOT NULL)
                """, Integer.class, record, record);
    }

    private UavProfileRequest profile(ProfileSpecifications specs, Long version) {
        return new UavProfileRequest(
                "DJI",
                "DC.1 profile",
                specs,
                List.of("SPRAYING"),
                null,
                null,
                null,
                null,
                null,
                "Verified source",
                version);
    }

    private PlanFixture plannedFlight(UUID profile, UUID drone) {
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
        var now = Timestamp.from(clock.instant());
        var start = Timestamp.from(clock.instant().plusSeconds(3600));
        var end = Timestamp.from(clock.instant().plusSeconds(7200));
        jdbc.update("""
                INSERT INTO tickets (id, code, title, created_by, status, created_at, updated_at, ticket_type,
                    source, assigned_manager_id)
                VALUES (?, 'DC1-TEST', 'DC.1 test', ?, 'IN_PROGRESS', ?, ?, 'MISSION_REQUEST', 'INTERNAL', ?)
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
                    soh_max_age_days, operating_parameters, created_by, created_at)
                VALUES (?, 900, 30, 30, 30, '{}', ?, ?)
                """, config, actor, now);
        jdbc.update("""
                INSERT INTO safety_policy_versions (id, policy_code, version_no, threshold_profile, decision_mapping)
                VALUES (?, 'DC1_TEST', 1, '{}', '{}')
                """, policy);
        jdbc.update("""
                INSERT INTO planning_runs (id, ticket_id, requirement_revision_no, operating_config_id, requested_by,
                    target_date, departure_mode, takeoff_geojson, landing_geojson, status, created_at)
                VALUES (?, ?, 1, ?, ?, ?, 'ON_SITE', '{}', '{}', 'SELECTED', ?)
                """, run, ticket, config, actor, LocalDate.now(clock), now);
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
                INSERT INTO drone_reservations (id, record_id, plan_version, drone_id, reserved_window, reserved_at)
                VALUES (?, ?, 1, ?, tstzrange(?, ?), ?)
                """, UUID.randomUUID(), record, drone, start, end, now);
        jdbc.update("""
                INSERT INTO operator_reservations (record_id, plan_version, operator_id, reserved_window, reserved_at)
                VALUES (?, 1, ?, tstzrange(?, ?), ?)
                """, record, pilot, start, end, now);
        jdbc.update("""
                INSERT INTO flight_assessments (id, record_id, plan_version, phase, state, result, input_snapshot,
                    created_at, operating_config_id, policy_version_id, trigger_kind, uav_profile_version_id)
                VALUES (?, ?, 1, 'PLANNING', 'VALID', 'FLY', '{}', ?, ?, ?, 'INITIAL', ?)
                """, assessment, record, now, config, policy, revision);
        return new PlanFixture(record, assessment, revision);
    }

    private record PlanFixture(UUID record, UUID assessment, UUID profileVersion) {}
}
