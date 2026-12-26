package com.fivebros.backend.fleet;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.fleet.dto.BatteryDtos.*;

@Repository
class BatteryRecords {
    static final String SOH_ORDER =
            " ORDER BY measured_at DESC, received_at DESC, source_row_number DESC NULLS LAST, id DESC";

    private static final String BATTERIES = """
            SELECT b.id, b.serial_number, b.uav_profile_id, p.model_name, b.nominal_capacity_ah, b.first_used_on,
                   CASE WHEN b.deactivated_at IS NOT NULL THEN 'RETIRED'
                        WHEN i.id IS NOT NULL THEN 'INSTALLED' ELSE 'UNASSIGNED' END AS status,
                   i.drone_id, d.name AS drone_name, i.slot_no, latest.soh_pct, latest.measured_at,
                   b.created_at, b.created_by, creator.full_name AS created_by_name, b.deactivated_at, b.version
            FROM batteries b
            LEFT JOIN user_accounts creator ON creator.id = b.created_by
            JOIN uav_profiles p ON p.id = b.uav_profile_id
            LEFT JOIN drone_battery_installations i ON i.battery_id = b.id AND i.removed_at IS NULL
            LEFT JOIN drones d ON d.id = i.drone_id
            LEFT JOIN LATERAL (
                SELECT soh_pct, measured_at FROM battery_readings
                WHERE battery_id = b.id AND soh_pct IS NOT NULL
                %s LIMIT 1
            ) latest ON true
            """.formatted(SOH_ORDER);

    private static final String HISTORY = """
            SELECT i.id, i.drone_id, d.name AS drone_name, i.slot_no, i.installed_at, i.installed_by,
                   i.removed_at, i.removed_by, i.change_reason, installer.full_name AS installed_by_name, remover.full_name AS removed_by_name
            FROM drone_battery_installations i JOIN drones d ON d.id = i.drone_id
            LEFT JOIN user_accounts installer ON installer.id = i.installed_by
            LEFT JOIN user_accounts remover ON remover.id = i.removed_by
            """;

    private final JdbcClient jdbc;

    BatteryRecords(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record SohAge(LocalDate today, Integer maxAgeDays, ZoneId zone) {
        Boolean expired(Instant measuredAt) {
            if (maxAgeDays == null || measuredAt == null) return null;
            return LocalDate.ofInstant(measuredAt, zone).isBefore(today.minusDays(maxAgeDays));
        }
    }

    SohAge sohAge(Instant now, ZoneId zone) {
        Integer days = jdbc.sql("""
                SELECT soh_max_age_days FROM operating_config_versions
                WHERE activated_at <= :now AND (retired_at IS NULL OR retired_at > :now)
                ORDER BY activated_at DESC, version_no DESC LIMIT 1
                """)
                .param("now", Timestamp.from(now))
                .query(Integer.class)
                .optional()
                .orElse(null);
        return new SohAge(LocalDate.ofInstant(now, zone), days, zone);
    }

    PageResponse<BatterySummary> list(String search, Status status, UUID profile, int page, int size, SohAge sohAge) {
        String filter = """
                FROM (%s) candidates
                WHERE strpos(lower(serial_number), :search) > 0
                    AND (CAST(:status AS text) IS NULL OR status = :status)
                    AND (CAST(:profile AS uuid) IS NULL OR uav_profile_id = :profile)
                """.formatted(BATTERIES);
        PageRequest paging = PageRequest.of(page, size);
        String term = search.strip().toLowerCase(Locale.ROOT);
        String statusCode = status == null ? null : status.name();
        long count = jdbc.sql("SELECT count(*) " + filter)
                .param("search", term)
                .param("status", statusCode)
                .param("profile", profile)
                .query(Long.class)
                .single();
        var items = jdbc.sql("SELECT * " + filter + " ORDER BY serial_number, id LIMIT :size OFFSET :offset")
                .param("search", term)
                .param("status", statusCode)
                .param("profile", profile)
                .param("size", size)
                .param("offset", paging.getOffset())
                .query((rs, row) -> summary(rs, sohAge))
                .list();
        return PageResponse.from(new PageImpl<>(items, paging, count));
    }

    Optional<BatterySummary> get(UUID id, SohAge sohAge) {
        return jdbc.sql(BATTERIES + " WHERE b.id = :id")
                .param("id", id)
                .query((rs, row) -> summary(rs, sohAge))
                .optional();
    }

    List<SohReading> sohHistory(UUID id) {
        return jdbc.sql("""
                SELECT r.id, soh_pct, measured_at, source_kind, measured_by, u.full_name AS measured_by_name
                FROM battery_readings r LEFT JOIN user_accounts u ON u.id = r.measured_by WHERE battery_id = :id AND soh_pct IS NOT NULL
                """ + SOH_ORDER)
                .param("id", id)
                .query((rs, row) -> sohReading(rs))
                .list();
    }

    Optional<SohReading> latestSoh(UUID id, Instant at) {
        return jdbc.sql("""
                SELECT r.id, soh_pct, measured_at, source_kind, measured_by, u.full_name AS measured_by_name
                FROM battery_readings r LEFT JOIN user_accounts u ON u.id = r.measured_by WHERE battery_id = :id AND soh_pct IS NOT NULL AND measured_at <= :at
                """ + SOH_ORDER + " LIMIT 1")
                .param("id", id)
                .param("at", Timestamp.from(at))
                .query((rs, row) -> sohReading(rs))
                .optional();
    }

    void saveInitialSoh(UUID id, BigDecimal percent, Instant measuredAt, UUID actor, Instant now) {
        saveSoh(id, percent, measuredAt, actor, now, "INITIAL", null, null);
    }

    SohReading saveSoh(
            UUID battery,
            BigDecimal percent,
            Instant measuredAt,
            UUID actor,
            Instant now,
            String source,
            UUID batch,
            Integer row) {
        UUID id = UUID.randomUUID();
        return jdbc.sql("""
                INSERT INTO battery_readings
                    (id, battery_id, measured_by, measured_at, soh_pct, reading_kind, source_kind, received_at,
                     import_batch_id, source_row_number)
                VALUES (:id, :battery, :actor, :measuredAt, :percent, 'SOH', :source, :now, :batch, :row)
                RETURNING (SELECT full_name FROM user_accounts WHERE id = :actor) AS measured_by_name
                """)
                .param("id", id)
                .param("battery", battery)
                .param("actor", actor)
                .param("measuredAt", Timestamp.from(measuredAt))
                .param("percent", percent)
                .param("source", source)
                .param("now", Timestamp.from(now))
                .param("batch", batch)
                .param("row", row)
                .query((rs, index) ->
                        new SohReading(id, percent, measuredAt, source, actor, rs.getString("measured_by_name")))
                .single();
    }

    void saveImportBatch(UUID batch, String fileReference, UUID actor, Instant now, int rows) {
        jdbc.sql("""
                INSERT INTO battery_import_batches
                    (id, storage_key, imported_by, imported_at, status, total_row_count,
                     accepted_row_count, rejected_row_count, finished_at)
                VALUES (:id, :file, :actor, :now, 'IMPORTED', :rows, :rows, 0, :now)
                """)
                .param("id", batch)
                .param("file", fileReference)
                .param("actor", actor)
                .param("now", Timestamp.from(now))
                .param("rows", rows)
                .update();
    }

    record ImportFile(String key, Instant importedAt) {}

    Optional<ImportFile> importFile(UUID batch) {
        return jdbc.sql("SELECT storage_key, imported_at FROM battery_import_batches WHERE id = :id")
                .param("id", batch)
                .query((rs, row) ->
                        new ImportFile(rs.getString(1), rs.getTimestamp(2).toInstant()))
                .optional();
    }

    Optional<Installation> activeInstallation(UUID batteryId) {
        return jdbc.sql(HISTORY + " WHERE i.battery_id = :battery AND i.removed_at IS NULL")
                .param("battery", batteryId)
                .query((rs, row) -> installation(rs))
                .optional();
    }

    List<Installation> installationHistory(UUID batteryId) {
        return jdbc.sql(HISTORY + " WHERE i.battery_id = :battery ORDER BY i.installed_at DESC, i.id DESC")
                .param("battery", batteryId)
                .query((rs, row) -> installation(rs))
                .list();
    }

    void install(UUID drone, UUID battery, int slot, UUID actor, Instant now, String reason) {
        jdbc.sql("""
                INSERT INTO drone_battery_installations
                    (id, drone_id, battery_id, slot_no, installed_at, installed_by, change_reason)
                VALUES (:id, :drone, :battery, :slot, :now, :actor, :reason)
                """)
                .param("id", UUID.randomUUID())
                .param("drone", drone)
                .param("battery", battery)
                .param("slot", slot)
                .param("now", Timestamp.from(now))
                .param("actor", actor)
                .param("reason", reason)
                .update();
    }

    void detach(UUID installation, UUID actor, Instant now, String reason) {
        jdbc.sql("""
                UPDATE drone_battery_installations
                SET removed_at = :now, removed_by = :actor, change_reason = :reason
                WHERE id = :id AND removed_at IS NULL
                """)
                .param("id", installation)
                .param("now", Timestamp.from(now))
                .param("actor", actor)
                .param("reason", reason)
                .update();
    }

    private static Installation installation(ResultSet rs) throws SQLException {
        return new Installation(
                rs.getObject("id", UUID.class),
                rs.getObject("drone_id", UUID.class),
                rs.getString("drone_name"),
                rs.getInt("slot_no"),
                instant(rs, "installed_at"),
                rs.getObject("installed_by", UUID.class),
                rs.getString("installed_by_name"),
                instant(rs, "removed_at"),
                rs.getObject("removed_by", UUID.class),
                rs.getString("removed_by_name"),
                rs.getString("change_reason"));
    }

    private static SohReading sohReading(ResultSet rs) throws SQLException {
        return new SohReading(
                rs.getObject("id", UUID.class),
                rs.getBigDecimal("soh_pct"),
                instant(rs, "measured_at"),
                rs.getString("source_kind"),
                rs.getObject("measured_by", UUID.class),
                rs.getString("measured_by_name"));
    }

    private static BatterySummary summary(ResultSet rs, SohAge sohAge) throws SQLException {
        Instant measuredAt = instant(rs, "measured_at");
        return new BatterySummary(
                rs.getObject("id", UUID.class),
                rs.getString("serial_number"),
                rs.getObject("uav_profile_id", UUID.class),
                rs.getString("model_name"),
                rs.getBigDecimal("nominal_capacity_ah"),
                rs.getObject("first_used_on", LocalDate.class),
                Status.valueOf(rs.getString("status")),
                rs.getObject("drone_id", UUID.class),
                rs.getString("drone_name"),
                rs.getObject("slot_no", Integer.class),
                rs.getBigDecimal("soh_pct"),
                measuredAt,
                sohAge.expired(measuredAt),
                instant(rs, "created_at"),
                rs.getObject("created_by", UUID.class),
                rs.getString("created_by_name"),
                instant(rs, "deactivated_at"),
                rs.getLong("version"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
