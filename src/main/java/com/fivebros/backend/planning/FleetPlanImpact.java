package com.fivebros.backend.planning;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.notification.InternalNotificationService;

/** DC.1 for changes to a drone or its shared profile. */
@Service
public class FleetPlanImpact {
    private static final String PLANS = """
            SELECT r.id AS record_id, t.id AS ticket_id, t.code, r.attempt_no,
                   p.plan_version, p.planned_start_at, p.drone_id, d.name AS drone_name,
                   COALESCE(current_manager.user_id, t.assigned_manager_id, p.planned_by) AS manager_id
            FROM flight_records r
            JOIN tickets t ON t.id = r.ticket_id
            JOIN LATERAL (
                SELECT * FROM flight_plan_versions
                WHERE record_id = r.id ORDER BY plan_version DESC LIMIT 1
            ) p ON true
            JOIN drones d ON d.id = p.drone_id
            LEFT JOIN user_roles current_manager ON current_manager.user_id = t.current_assignee_id
                AND current_manager.role = 'MANAGER'
            WHERE r.status = 'PLANNED'
              AND CASE WHEN :byProfile THEN d.uav_profile_id = :target ELSE d.id = :target END
            ORDER BY r.id
            """;

    private final JdbcClient jdbc;

    private final InternalNotificationService notifications;

    public FleetPlanImpact(JdbcClient jdbc, InternalNotificationService notifications) {
        this.jdbc = jdbc;
        this.notifications = notifications;
    }

    public record PlannedFlight(
            UUID recordId,
            UUID ticketId,
            String code,
            int attemptNo,
            int planVersion,
            Instant plannedStart,
            UUID droneId,
            String droneName,
            UUID managerId) {}

    public record AssessmentImpact(PlannedFlight flight, UUID assessmentId) {}

    public List<AssessmentImpact> preview(UUID target, boolean byProfile) {
        return plans(target, byProfile, false).stream()
                .flatMap(plan -> affectedAssessments(plan).stream().map(id -> new AssessmentImpact(plan, id)))
                .toList();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void invalidate(UUID target, boolean byProfile, boolean release, String reason, UUID actor, Instant now) {
        for (PlannedFlight plan : plans(target, byProfile, true)) {
            var changes = jdbc.sql("""
                    UPDATE flight_assessments
                    SET state = 'STALE', stale_at = :now, stale_reason_code = :reason, staled_by = :actor
                    WHERE record_id = :record AND plan_version = :version
                      AND state NOT IN ('STALE', 'SUPERSEDED', 'EXPIRED') AND stale_at IS NULL
                    RETURNING id
                    """)
                    .param("now", Timestamp.from(now))
                    .param("reason", reason)
                    .param("actor", actor)
                    .param("record", plan.recordId())
                    .param("version", plan.planVersion())
                    .query(UUID.class)
                    .list();
            boolean released = release && releaseReservations(plan, reason, now);
            if (!changes.isEmpty()) {
                notifyManager(
                        plan,
                        changes.getFirst(),
                        "ASSESSMENT_STALE",
                        "Đánh giá cần thực hiện lại sau khi dữ liệu drone thay đổi.",
                        now);
            }
            if (released) {
                notifyManager(
                        plan, null, "DRONE_RELEASED", "Đã giải phóng giữ chỗ. Cần lập lại kế hoạch cho lượt bay.", now);
            }
        }
    }

    private List<PlannedFlight> plans(UUID target, boolean byProfile, boolean lock) {
        return jdbc.sql(PLANS + (lock ? " FOR UPDATE OF r" : ""))
                .param("target", target)
                .param("byProfile", byProfile)
                .query((rs, row) -> new PlannedFlight(
                        rs.getObject("record_id", UUID.class),
                        rs.getObject("ticket_id", UUID.class),
                        rs.getString("code"),
                        rs.getInt("attempt_no"),
                        rs.getInt("plan_version"),
                        rs.getTimestamp("planned_start_at").toInstant(),
                        rs.getObject("drone_id", UUID.class),
                        rs.getString("drone_name"),
                        rs.getObject("manager_id", UUID.class)))
                .list();
    }

    private List<UUID> affectedAssessments(PlannedFlight plan) {
        return jdbc.sql("""
                SELECT id FROM flight_assessments
                WHERE record_id = :record AND plan_version = :version
                  AND state NOT IN ('STALE', 'SUPERSEDED', 'EXPIRED') AND stale_at IS NULL
                ORDER BY created_at DESC, id
                """)
                .param("record", plan.recordId())
                .param("version", plan.planVersion())
                .query(UUID.class)
                .list();
    }

    private boolean releaseReservations(PlannedFlight plan, String reason, Instant now) {
        int released = release("drone_reservations", plan, reason, now);
        released += release("battery_reservations", plan, reason, now);
        released += release("operator_reservations", plan, reason, now);
        return released > 0;
    }

    private int release(String table, PlannedFlight plan, String reason, Instant now) {
        return jdbc.sql("""
                UPDATE %s SET released_at = :now, release_reason_code = :reason
                WHERE record_id = :record AND plan_version = :version AND released_at IS NULL
                """.formatted(table))
                .param("now", Timestamp.from(now))
                .param("reason", reason)
                .param("record", plan.recordId())
                .param("version", plan.planVersion())
                .update();
    }

    private void notifyManager(PlannedFlight plan, UUID assessmentId, String event, String message, Instant now) {
        notifications.create(plan.managerId(), event, plan.ticketId(), plan.recordId(), assessmentId, message, now);
    }
}
