package com.fivebros.backend.flight;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.fivebros.backend.flight.dto.PreflightBatteryDtos.SocInput;

@Repository
class PreflightBatteryRepository {
    private static final String CURRENT_PLAN = """
            SELECT r.id, r.ticket_id, r.attempt_no, r.status AS record_status, p.plan_version, p.drone_id,
                   p.operator_id, d.status AS drone_status, d.name AS drone_name, u.battery_count
            FROM flight_records r
            LEFT JOIN LATERAL (
                SELECT plan_version, drone_id, operator_id
                FROM flight_plan_versions WHERE record_id = r.id ORDER BY plan_version DESC LIMIT 1
            ) p ON true
            LEFT JOIN drones d ON d.id = p.drone_id
            LEFT JOIN uav_profiles f ON f.id = d.uav_profile_id
            LEFT JOIN uav_profile_versions u ON u.id = f.current_version_id
            WHERE r.id = :id
            """;

    private final JdbcClient jdbc;

    PreflightBatteryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record Plan(
            UUID record,
            UUID ticket,
            int attempt,
            String recordStatus,
            Integer version,
            UUID drone,
            UUID operator,
            String droneStatus,
            String droneName,
            Integer batteryCount) {}

    record Installed(UUID id, String serial, int slot, boolean reserved, boolean compatible) {}

    record StoredSoc(UUID battery, UUID reading, BigDecimal percent, Instant measuredAt, String source) {}

    Optional<Plan> currentPlan(UUID record) {
        return jdbc.sql(CURRENT_PLAN)
                .param("id", record)
                .query((rs, row) -> new Plan(
                        rs.getObject("id", UUID.class),
                        rs.getObject("ticket_id", UUID.class),
                        rs.getInt("attempt_no"),
                        rs.getString("record_status"),
                        rs.getObject("plan_version", Integer.class),
                        rs.getObject("drone_id", UUID.class),
                        rs.getObject("operator_id", UUID.class),
                        rs.getString("drone_status"),
                        rs.getString("drone_name"),
                        rs.getObject("battery_count", Integer.class)))
                .optional();
    }

    boolean lockDrone(UUID drone) {
        return jdbc.sql("SELECT id FROM drones WHERE id = :drone FOR UPDATE")
                .param("drone", drone)
                .query(UUID.class)
                .optional()
                .isPresent();
    }

    boolean lockRecord(UUID record) {
        return jdbc.sql("SELECT id FROM flight_records WHERE id = :record FOR UPDATE")
                .param("record", record)
                .query(UUID.class)
                .optional()
                .isPresent();
    }

    List<Installed> installed(Plan plan) {
        return jdbc.sql("""
                SELECT b.id, b.serial_number, i.slot_no,
                       br.id IS NOT NULL AS reserved,
                       b.deactivated_at IS NULL AND b.uav_profile_id = d.uav_profile_id AS compatible
                FROM drone_battery_installations i
                JOIN drones d ON d.id = i.drone_id
                JOIN batteries b ON b.id = i.battery_id
                LEFT JOIN battery_reservations br
                  ON br.battery_installation_id = i.id AND br.battery_id = b.id
                  AND br.drone_id = d.id AND br.record_id = :record AND br.plan_version = :version
                  AND br.released_at IS NULL
                WHERE i.drone_id = :drone AND i.removed_at IS NULL
                ORDER BY i.slot_no
                """)
                .param("record", plan.record())
                .param("version", plan.version())
                .param("drone", plan.drone())
                .query((rs, row) -> new Installed(
                        rs.getObject("id", UUID.class),
                        rs.getString("serial_number"),
                        rs.getInt("slot_no"),
                        rs.getBoolean("reserved"),
                        rs.getBoolean("compatible")))
                .list();
    }

    Integer socTtl(Instant at) {
        return jdbc.sql("""
                SELECT soc_ttl_minutes FROM operating_config_versions
                WHERE activated_at <= :at AND (retired_at IS NULL OR retired_at > :at)
                ORDER BY activated_at DESC, version_no DESC LIMIT 1
                """)
                .param("at", Timestamp.from(at))
                .query(Integer.class)
                .optional()
                .orElse(null);
    }

    Optional<UUID> latestCheck(Plan plan) {
        return jdbc.sql("""
                SELECT p.id FROM preflight_checks p
                WHERE p.record_id = :record AND p.plan_version = :version
                  AND EXISTS (SELECT 1 FROM preflight_battery_checks b WHERE b.preflight_check_id = p.id)
                ORDER BY p.checked_at DESC, p.id DESC LIMIT 1
                """)
                .param("record", plan.record())
                .param("version", plan.version())
                .query(UUID.class)
                .optional();
    }

    List<StoredSoc> readings(UUID check) {
        return jdbc.sql("""
                SELECT r.battery_id, r.id, r.soc_pct, r.measured_at, r.source_kind
                FROM preflight_battery_checks b
                JOIN battery_readings r ON r.id = b.soc_reading_id AND r.record_id = b.record_id
                WHERE b.preflight_check_id = :check AND r.reading_kind = 'SOC' AND r.source_kind = 'MANUAL'
                """)
                .param("check", check)
                .query((rs, row) -> new StoredSoc(
                        rs.getObject("battery_id", UUID.class),
                        rs.getObject("id", UUID.class),
                        rs.getBigDecimal("soc_pct"),
                        instant(rs, "measured_at"),
                        rs.getString("source_kind")))
                .list();
    }

    UUID insertDraftCheck(Plan plan, Instant now, Instant validUntil) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO preflight_checks
                    (id, record_id, plan_version, operator_id, outcome, checked_at, checklist_snapshot,
                     drone_status_at_check, hold_reason_code, valid_until)
                VALUES (:id, :record, :version, :operator, 'HOLD', :now, '{"batteryInputsCaptured":true}'::jsonb,
                    :status, 'PREFLIGHT_RECHECK_REQUIRED', :until)
                """)
                .param("id", id)
                .param("record", plan.record())
                .param("version", plan.version())
                .param("operator", plan.operator())
                .param("now", Timestamp.from(now))
                .param("status", plan.droneStatus())
                .param("until", Timestamp.from(validUntil))
                .update();
        return id;
    }

    UUID insertSoc(Plan plan, SocInput input, Instant now) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO battery_readings
                    (id, battery_id, record_id, measured_by, measured_at, soc_pct, reading_kind, source_kind, received_at)
                VALUES (:id, :battery, :record, :operator, :measured, :percent, 'SOC', 'MANUAL', :now)
                """)
                .param("id", id)
                .param("battery", input.batteryId())
                .param("record", plan.record())
                .param("operator", plan.operator())
                .param("measured", Timestamp.from(input.measuredAt()))
                .param("percent", input.socPercent())
                .param("now", Timestamp.from(now))
                .update();
        return id;
    }

    void link(Plan plan, UUID check, UUID battery, UUID soc, UUID soh, String result, String reason) {
        jdbc.sql("""
                INSERT INTO preflight_battery_checks
                    (preflight_check_id, record_id, plan_version, battery_id, soc_reading_id,
                     soh_reading_id, result_code, reason)
                VALUES (:check, :record, :version, :battery, :soc, :soh, :result, :reason)
                """)
                .param("check", check)
                .param("record", plan.record())
                .param("version", plan.version())
                .param("battery", battery)
                .param("soc", soc)
                .param("soh", soh)
                .param("result", result)
                .param("reason", reason)
                .update();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getTimestamp(column).toInstant();
    }
}
