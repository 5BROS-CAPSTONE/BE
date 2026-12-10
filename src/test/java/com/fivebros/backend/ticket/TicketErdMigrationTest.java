package com.fivebros.backend.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import com.fivebros.backend.support.TestDatabase;

class TicketErdMigrationTest {
    @Test
    void upgradesLegacyTicketsAndEnforcesFollowUpAndNotificationLinks() {
        TestDatabase database = TestDatabase.create();
        SingleConnectionDataSource dataSource =
                new SingleConnectionDataSource(database.url(), database.username(), database.password(), true);
        try {
            flyway(dataSource, "20261210120000").migrate();
            var db = new JdbcTemplate(dataSource);
            UUID ticket = UUID.randomUUID();
            UUID closed = UUID.randomUUID();
            UUID followUp = UUID.randomUUID();
            seedLegacyData(db, ticket, closed, followUp);
            Flyway upgraded = flyway(dataSource, "20261210130001");
            assertThat(upgraded.migrate().migrationsExecuted).isEqualTo(2);
            upgraded.validate();
            verifyUpgrade(db, ticket, closed, followUp);
        } finally {
            dataSource.destroy();
            database.drop();
        }
    }

    private void seedLegacyData(JdbcTemplate db, UUID ticket, UUID closed, UUID followUp) {
        // The main test UUID is reused across tables for fixture references.
        db.update("""
                INSERT INTO public.user_accounts
                    (id, email, full_name, password_hash, created_at, updated_at, status)
                VALUES (?, 'ticket@example.test', 'Planner', 'password-hash', now(), now(), 'ACTIVE')
                """, ticket);
        db.update("""
                INSERT INTO public.mission_types
                    (id, code, name, required_field_schema, operating_parameters, is_active)
                VALUES (?, 'SPRAY', 'Spray', '{}', '{}', true)
                """, ticket);
        db.update("""
                INSERT INTO public.tickets
                    (id, code, created_by, status, created_at, ticket_type, source, mission_type_id, mission_status)
                VALUES (?, 'T-1', ?, 'SUBMITTED', TIMESTAMPTZ '2026-01-01 10:00:00+00',
                        'MISSION_REQUEST', 'INTERNAL', ?, 'ABORTED'),
                       (?, 'T-2', ?, 'CLOSED', now(), 'MISSION_REQUEST', 'INTERNAL', NULL, 'COMPLETED'),
                       (?, 'T-3', ?, 'SUBMITTED', now(), 'MISSION_REQUEST', 'INTERNAL', NULL, 'DEFINED')
                """, ticket, ticket, ticket, closed, ticket, followUp, ticket);
        db.update("UPDATE public.tickets SET resolution_outcome = 'COMPLETED' WHERE id = ?", closed);
        db.update("""
                INSERT INTO public.ticket_requirement_revisions
                    (ticket_id, revision_no, terms_snapshot, proposed_by, proposed_at, revision_status)
                VALUES (?, 1, '{"agreed":true}', ?, now(), 'APPLIED')
                """, ticket, ticket);
        db.update("""
                INSERT INTO public.flight_records (id, ticket_id, attempt_no, previous_record_id, status, created_at)
                VALUES (?, ?, 1, NULL, 'ABORTED', now()), (?, ?, 2, ?, 'COMPLETED', now())
                """, ticket, ticket, followUp, ticket, ticket);
        db.update("""
                INSERT INTO public.uav_profiles
                    (id, manufacturer, model_name, identity_key, created_by, updated_by, created_at, updated_at)
                VALUES (?, 'Maker', 'Model', 'maker:model', ?, ?, now(), now())
                """, ticket, ticket, ticket);
        db.update("""
                INSERT INTO public.drones
                    (id, serial, serial_key, name, uav_profile_id, status, created_by, updated_by, created_at, updated_at)
                VALUES (?, 'SERIAL', 'serial', 'Drone', ?, 'AVAILABLE', ?, ?, now(), now())
                """, ticket, ticket, ticket, ticket);
        db.update("""
                INSERT INTO public.operating_config_versions
                    (id, version_no, weather_ttl_minutes, soc_ttl_minutes, soh_max_age_days,
                     operating_parameters, created_by, created_at)
                VALUES (?, 1, 30, 30, 30, '{}', ?, now())
                """, ticket, ticket);
        db.update("""
                INSERT INTO public.planning_runs
                    (id, ticket_id, requirement_revision_no, operating_config_id, requested_by, target_date,
                     departure_mode, takeoff_geojson, landing_geojson, status, created_at)
                VALUES (?, ?, 1, ?, ?, CURRENT_DATE, 'ON_SITE', '{}', '{}', 'ACCEPTED', now())
                """, ticket, ticket, ticket, ticket);
        db.update("""
                INSERT INTO public.planning_time_options (id, planning_run_id, starts_at, ends_at, estimate_basis)
                VALUES (?, ?, now(), now() + INTERVAL '1 hour', '{}')
                """, ticket, ticket);
        db.update("""
                INSERT INTO public.planning_drone_options (id, time_option_id, drone_id, is_available, evaluated_at)
                VALUES (?, ?, ?, true, now())
                """, ticket, ticket, ticket);
        db.update("""
                INSERT INTO public.planning_operator_options
                    (id, time_option_id, operator_id, is_eligible, is_available, evaluated_at)
                VALUES (?, ?, ?, true, true, now())
                """, ticket, ticket, ticket);
        db.update("""
                INSERT INTO public.flight_plan_versions
                    (record_id, plan_version, ticket_id, requirement_revision_no, drone_id, planned_by,
                     save_request_id, planned_start_at, planned_end_at, departure_mode, takeoff_geojson,
                     landing_geojson, work_area_geojson, work_area_m2, created_at, planning_run_id, time_option_id,
                     drone_option_id, operator_id, operator_option_id, resource_checked_at, resource_check_snapshot)
                SELECT id, 1, ticket_id, 1, ticket_id, ticket_id, gen_random_uuid(), now(),
                       now() + INTERVAL '1 hour', 'ON_SITE', '{}', '{}', '{"type":"Polygon","coordinates":[]}', 125,
                       now(), ticket_id, ticket_id, ticket_id, ticket_id, ticket_id, now(), '{}'
                FROM public.flight_records WHERE ticket_id = ?
                """, ticket);
        db.update("""
                INSERT INTO public.safety_policy_versions
                    (id, policy_code, version_no, threshold_profile, decision_mapping)
                VALUES (?, 'TEST', 1, '{}', '{}')
                """, ticket);
        db.update("""
                INSERT INTO public.flight_assessments
                    (id, record_id, plan_version, phase, state, input_snapshot, created_at,
                     operating_config_id, policy_version_id, trigger_kind)
                VALUES (?, ?, 1, 'PLAN_REVIEW', 'STALE', '{}', now(), ?, ?, 'MANUAL')
                """, ticket, followUp, ticket, ticket);
    }

    private void verifyUpgrade(JdbcTemplate db, UUID ticket, UUID closed, UUID followUp) {
        assertThat(db.queryForObject("SELECT status FROM public.tickets WHERE id = ?", String.class, ticket))
                .isEqualTo("IN_PROGRESS");
        assertThat(db.queryForObject("SELECT status FROM public.tickets WHERE id = ?", String.class, followUp))
                .isEqualTo("DEFINED");
        assertThat(db.queryForObject("SELECT status FROM public.tickets WHERE id = ?", String.class, closed))
                .isEqualTo("CLOSED");
        assertThat(db.queryForObject(
                        "SELECT resolution_outcome FROM public.tickets WHERE id = ?", String.class, closed))
                .isEqualTo("COMPLETED");
        assertThat(db.queryForObject("SELECT version FROM public.tickets WHERE id = ?", Long.class, ticket))
                .isZero();
        assertThat(db.queryForObject("""
                SELECT updated_at = created_at FROM public.tickets WHERE id = ?
                """, Boolean.class, ticket)).isTrue();
        assertThat(db.queryForObject("""
                SELECT before_data->>'mission_status' FROM public.audit_events
                WHERE action_code = 'MIGRATE_MISSION_FIELDS' AND ticket_id = ?
                """, String.class, ticket)).isEqualTo("ABORTED");
        assertThat(db.queryForObject("""
                SELECT mission_type_id FROM public.ticket_requirement_revisions WHERE ticket_id = ? AND revision_no = 1
                """, UUID.class, ticket)).isEqualTo(ticket);
        assertThat(db.queryForObject("""
                SELECT terms_snapshot->>'agreed' FROM public.ticket_requirement_revisions WHERE ticket_id = ?
                """, String.class, ticket)).isEqualTo("true");
        assertThatThrownBy(() -> insertRevision(db, ticket, "APPLIED"))
                .isInstanceOf(DataIntegrityViolationException.class);
        db.update("""
                UPDATE public.ticket_requirement_revisions SET revision_status = 'SUPERSEDED' WHERE ticket_id = ?
                """, ticket);
        insertRevision(db, ticket, "APPLIED");

        assertThat(db.queryForObject("SELECT status FROM public.flight_records WHERE id = ?", String.class, ticket))
                .isEqualTo("ABORTED");
        assertThat(db.queryForObject("""
                SELECT created_by = ? AND scope_geojson->>'type' = 'Polygon' AND scope_area_m2 = 125
                FROM public.flight_records WHERE id = ?
                """, Boolean.class, ticket, followUp)).isTrue();
        assertThatThrownBy(() -> db.update("""
                INSERT INTO public.flight_records
                    (id, ticket_id, attempt_no, previous_record_id, status, created_at, created_by)
                VALUES (?, ?, 3, ?, 'PLANNED', now(), ?)
                """, UUID.randomUUID(), ticket, followUp, ticket))
                .isInstanceOf(DataIntegrityViolationException.class);
        db.update("""
                INSERT INTO public.flight_records
                    (id, ticket_id, attempt_no, previous_record_id, status, created_at, created_by, scope_geojson)
                VALUES (?, ?, 3, ?, 'PLANNED', now(), ?, '{"type":"Polygon","coordinates":[]}')
                """, UUID.randomUUID(), ticket, followUp, ticket);
        db.update("UPDATE public.planning_runs SET previous_record_id = ? WHERE id = ?", followUp, ticket);
        db.update("""
                INSERT INTO public.flight_records (id, ticket_id, attempt_no, status, created_at, created_by)
                VALUES (?, ?, 1, 'COMPLETED', now(), ?)
                """, closed, closed, ticket);
        assertThatThrownBy(() -> db.update(
                        "UPDATE public.planning_runs SET previous_record_id = ? WHERE id = ?", closed, ticket))
                .isInstanceOf(DataIntegrityViolationException.class);

        insertNotification(db, ticket, ticket, followUp, ticket);
        assertThatThrownBy(() -> insertNotification(db, ticket, closed, null, ticket))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertNotification(db, ticket, ticket, ticket, ticket))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertNotification(db, ticket, closed, followUp, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(db.queryForObject("""
                SELECT count(*) FROM public.internal_notifications WHERE recipient_id = ? AND read_at IS NULL
                """, Integer.class, ticket)).isEqualTo(1);
    }

    private void insertRevision(JdbcTemplate db, UUID ticket, String status) {
        db.update("""
                INSERT INTO public.ticket_requirement_revisions
                    (ticket_id, revision_no, terms_snapshot, proposed_by, proposed_at, revision_status)
                VALUES (?, 2, '{}', ?, now(), ?)
                """, ticket, ticket, status);
    }

    private void insertNotification(JdbcTemplate db, UUID recipient, UUID ticket, UUID record, UUID assessment) {
        db.update("""
                INSERT INTO public.internal_notifications
                    (id, recipient_id, event_code, ticket_id, record_id, assessment_id, message, created_at)
                VALUES (?, ?, 'ASSESSMENT_STALE', ?, ?, ?, 'Review the assessment again', now())
                """, UUID.randomUUID(), recipient, ticket, record, assessment);
    }

    private Flyway flyway(SingleConnectionDataSource dataSource, String target) {
        return Flyway.configure()
                .dataSource(dataSource)
                .defaultSchema("app")
                .schemas("app")
                .locations("classpath:db/migration/common", "classpath:db/migration/postgresql")
                .sqlMigrationPrefix("")
                .sqlMigrationSeparator("_")
                .target(target)
                .load();
    }
}
