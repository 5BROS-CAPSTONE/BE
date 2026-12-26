package com.fivebros.backend.fleet;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.fivebros.backend.fleet.dto.FleetLifecycleDtos.*;

@Repository
class FleetLifecycleRepository {
    private final JdbcClient jdbc;

    FleetLifecycleRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Map<UUID, String> actorNames(Stream<UUID> actors) {
        var ids = actors.filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return Map.of();
        return jdbc
                .sql("SELECT id, full_name FROM user_accounts WHERE id IN (:ids)")
                .param("ids", ids)
                .query((rs, row) -> Map.entry(rs.getObject("id", UUID.class), rs.getString("full_name")))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    List<InstalledBattery> installedBatteries(UUID drone) {
        return jdbc.sql("""
                SELECT b.id, b.serial_number, b.uav_profile_id, b.nominal_capacity_ah, b.deactivated_at,
                       i.slot_no, i.installed_at, reading.soh_pct
                FROM drone_battery_installations i
                JOIN batteries b ON b.id = i.battery_id
                LEFT JOIN LATERAL (
                    SELECT soh_pct FROM battery_readings WHERE battery_id = b.id AND soh_pct IS NOT NULL
                    %s LIMIT 1
                ) reading ON true
                WHERE i.drone_id = :drone AND i.removed_at IS NULL
                ORDER BY i.slot_no
                """.formatted(BatteryRecords.SOH_ORDER))
                .param("drone", drone)
                .query((rs, row) -> new InstalledBattery(
                        rs.getObject("id", UUID.class),
                        rs.getString("serial_number"),
                        rs.getObject("uav_profile_id", UUID.class),
                        rs.getBigDecimal("nominal_capacity_ah"),
                        rs.getInt("slot_no"),
                        instant(rs, "installed_at"),
                        rs.getBigDecimal("soh_pct"),
                        rs.getTimestamp("deactivated_at") == null))
                .list();
    }

    void detachBatteries(UUID drone, UUID actor, Instant now) {
        jdbc.sql("""
                UPDATE drone_battery_installations
                SET removed_at = :now, removed_by = :actor, change_reason = 'DRONE_RETIRED'
                WHERE drone_id = :drone AND removed_at IS NULL
                """)
                .param("now", Timestamp.from(now))
                .param("actor", actor)
                .param("drone", drone)
                .update();
    }

    List<Reservation> reservations(UUID drone) {
        return jdbc.sql("""
                SELECT r.id, t.code, r.attempt_no, r.status,
                       lower(d.reserved_window) AS start_at, upper(d.reserved_window) AS end_at
                FROM drone_reservations d
                JOIN flight_records r ON r.id = d.record_id
                JOIN tickets t ON t.id = r.ticket_id
                WHERE d.drone_id = :drone AND d.released_at IS NULL AND r.status IN ('PLANNED', 'IN_FLIGHT')
                ORDER BY start_at, r.id
                """)
                .param("drone", drone)
                .query((rs, row) -> new Reservation(
                        rs.getObject("id", UUID.class),
                        rs.getString("code"),
                        rs.getInt("attempt_no"),
                        rs.getString("status"),
                        instant(rs, "start_at"),
                        instant(rs, "end_at")))
                .list();
    }

    void recordStatus(
            UUID drone,
            String previous,
            DroneStatus next,
            String code,
            String detail,
            UUID actor,
            Instant now,
            UUID maintenance) {
        jdbc.sql("""
                INSERT INTO drone_status_events
                    (id, drone_id, previous_status, new_status, reason_code, reason_detail,
                     changed_by, changed_at, maintenance_id)
                VALUES (:id, :drone, :previous, :next, :code, :detail, :actor, :now, :maintenance)
                """)
                .param("id", UUID.randomUUID())
                .param("drone", drone)
                .param("previous", previous)
                .param("next", next.name())
                .param("code", code)
                .param("detail", detail)
                .param("actor", actor)
                .param("now", Timestamp.from(now))
                .param("maintenance", maintenance)
                .update();
    }

    List<StatusEvent> history(UUID drone) {
        return jdbc.sql("""
                SELECT e.*, u.full_name FROM drone_status_events e
                LEFT JOIN user_accounts u ON u.id = e.changed_by
                WHERE e.drone_id = :drone ORDER BY e.changed_at DESC, e.id
                """)
                .param("drone", drone)
                .query((rs, row) -> new StatusEvent(
                        rs.getString("previous_status"),
                        rs.getString("new_status"),
                        rs.getString("reason_code"),
                        rs.getString("reason_detail"),
                        rs.getObject("changed_by", UUID.class),
                        rs.getString("full_name"),
                        instant(rs, "changed_at"),
                        rs.getObject("maintenance_id", UUID.class),
                        rs.getObject("record_id", UUID.class)))
                .list();
    }

    List<InformationChange> informationHistory(UUID drone) {
        return jdbc.sql("""
                SELECT fields.name, a.before_data ->> fields.name AS old_value,
                       a.after_data ->> fields.name AS new_value, a.actor_id, a.occurred_at, u.full_name
                FROM audit_events a
                LEFT JOIN user_accounts u ON u.id = a.actor_id
                CROSS JOIN (VALUES ('name'), ('uavProfile')) AS fields(name)
                WHERE a.entity_type = 'DRONE' AND a.entity_key = :drone AND a.action_code = 'UPDATE'
                  AND a.before_data ->> fields.name IS DISTINCT FROM a.after_data ->> fields.name
                ORDER BY a.occurred_at DESC, a.id, fields.name
                """)
                .param("drone", drone.toString())
                .query((rs, row) -> new InformationChange(
                        rs.getString("name"),
                        rs.getString("old_value"),
                        rs.getString("new_value"),
                        rs.getObject("actor_id", UUID.class),
                        rs.getString("full_name"),
                        instant(rs, "occurred_at")))
                .list();
    }

    void writeParts(UUID maintenance, List<MaintenancePart> parts) {
        if (parts == null) return;
        for (int i = 0; i < parts.size(); i++) {
            MaintenancePart part = parts.get(i);
            jdbc.sql("""
                    INSERT INTO drone_maintenance_parts
                        (maintenance_id, line_no, part_name, part_number, quantity, notes)
                    VALUES (:id, :line, :name, :number, :quantity, :notes)
                    """)
                    .param("id", maintenance)
                    .param("line", i + 1)
                    .param("name", part.name().strip())
                    .param("number", UavProfile.clean(part.partNumber()))
                    .param("quantity", part.quantity())
                    .param("notes", UavProfile.clean(part.notes()))
                    .update();
        }
    }

    List<MaintenancePart> parts(UUID maintenance) {
        return jdbc.sql("""
                SELECT part_name, part_number, quantity, notes FROM drone_maintenance_parts
                WHERE maintenance_id = :id ORDER BY line_no
                """)
                .param("id", maintenance)
                .query((rs, row) -> new MaintenancePart(
                        rs.getString("part_name"),
                        rs.getString("part_number"),
                        rs.getInt("quantity"),
                        rs.getString("notes")))
                .list();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
