package com.fivebros.backend.planning;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.audit.AuditCodes;
import com.fivebros.backend.audit.AuditService;
import com.fivebros.backend.notification.InternalNotificationService;

/** DC.1 for changes to a field, drone, or shared UAV Profile. */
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
              AND CASE WHEN :byField THEN EXISTS (
                    SELECT 1 FROM ticket_requirement_revisions rev
                    WHERE rev.ticket_id = p.ticket_id AND rev.revision_no = p.requirement_revision_no
                      AND rev.field_id = :target
                  )
                  WHEN :byProfile THEN d.uav_profile_id = :target ELSE d.id = :target END
            ORDER BY r.id
            """;

    private final JdbcClient jdbc;

    private final InternalNotificationService notifications;

    private final AuditService audit;

    public FleetPlanImpact(JdbcClient jdbc, InternalNotificationService notifications, AuditService audit) {
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.audit = audit;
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
        return plans(target, byProfile, false, false).stream()
                .flatMap(plan -> affectedAssessments(plan).stream().map(id -> new AssessmentImpact(plan, id)))
                .toList();
    }

    public List<PlannedFlight> previewField(UUID field) {
        return plans(field, false, true, false);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void invalidate(UUID target, boolean byProfile, boolean release, String reason, UUID actor, Instant now) {
        invalidatePlans(plans(target, byProfile, false, true), false, release, reason, actor, now);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void invalidateField(UUID field, boolean release, String reason, UUID actor, Instant now) {
        invalidatePlans(plans(field, false, true, true), true, release, reason, actor, now);
    }

    public boolean fieldInFlight(UUID field) {
        return jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM flight_records r
                    JOIN LATERAL (
                        SELECT ticket_id, requirement_revision_no FROM flight_plan_versions
                        WHERE record_id = r.id ORDER BY plan_version DESC LIMIT 1
                    ) p ON true
                    JOIN ticket_requirement_revisions rev ON rev.ticket_id = p.ticket_id
                        AND rev.revision_no = p.requirement_revision_no
                    WHERE r.status = 'IN_FLIGHT' AND rev.field_id = :field
                )
                """).param("field", field).query(Boolean.class).single();
    }

    /**
     * Hủy các lượt chưa bay của một phiếu và trả lại drone, pin, Operator đã giữ. Lượt đã kết thúc giữ nguyên.
     *
     * @return false khi còn lượt đang bay; lúc đó không có gì bị thay đổi
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean cancelTicketFlights(UUID ticket, String reason, UUID actor, Instant now) {
        record Flight(UUID id, String status) {}
        List<Flight> flights = jdbc.sql(
                        "SELECT id, status FROM flight_records WHERE ticket_id = :ticket ORDER BY id FOR UPDATE")
                .param("ticket", ticket)
                .query((rs, row) -> new Flight(rs.getObject("id", UUID.class), rs.getString("status")))
                .list();
        if (flights.stream().anyMatch(flight -> "IN_FLIGHT".equals(flight.status()))) return false;
        for (Flight flight : flights) {
            if ("PLANNED".equals(flight.status()))
                cancelFlight(ticket, flight.id(), flight.status(), reason, actor, now);
        }
        return true;
    }

    private void cancelFlight(UUID ticket, UUID flight, String status, String reason, UUID actor, Instant now) {
        for (String table : List.of("drone_reservations", "battery_reservations", "operator_reservations")) {
            jdbc.sql("""
                    UPDATE %s SET released_at = :now, release_reason_code = 'TICKET_CANCELLED'
                    WHERE record_id = :record AND released_at IS NULL
                    """.formatted(table))
                    .param("now", Timestamp.from(now))
                    .param("record", flight)
                    .update();
        }
        jdbc.sql("""
                UPDATE flight_assessments
                SET state = 'STALE', stale_at = :now, stale_reason_code = 'TICKET_CANCELLED', staled_by = :actor
                WHERE record_id = :record AND state NOT IN ('STALE', 'SUPERSEDED', 'EXPIRED') AND stale_at IS NULL
                """)
                .param("now", Timestamp.from(now))
                .param("actor", actor)
                .param("record", flight)
                .update();
        jdbc.sql("""
                UPDATE flight_approvals
                SET revoked_at = :now, revoked_by = :actor, revocation_reason = 'TICKET_CANCELLED'
                WHERE record_id = :record AND revoked_at IS NULL
                """)
                .param("now", Timestamp.from(now))
                .param("actor", actor)
                .param("record", flight)
                .update();
        jdbc.sql("UPDATE flight_records SET status = 'CANCELLED' WHERE id = :record")
                .param("record", flight)
                .update();
        jdbc.sql("""
                SELECT operator_id FROM flight_plan_versions
                WHERE record_id = :record ORDER BY plan_version DESC LIMIT 1
                """)
                .param("record", flight)
                .query(UUID.class)
                .optional()
                .ifPresent(operator -> notifications.create(
                        operator, "FLIGHT_CANCELLED", ticket, flight, null, "Lượt bay đã hủy theo phiếu.", now));
        audit.recordForTicket(
                ticket,
                actor,
                AuditCodes.Entity.FLIGHT_RECORD,
                flight,
                AuditCodes.Action.CANCEL,
                Map.of("status", status),
                Map.of("status", "CANCELLED"),
                reason);
    }

    private void invalidatePlans(
            List<PlannedFlight> plans, boolean field, boolean release, String reason, UUID actor, Instant now) {
        for (PlannedFlight plan : plans) {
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
            if (field) revokeFieldApprovals(plan, reason, actor, now);
            if (!changes.isEmpty() || field) {
                notifyManager(
                        plan,
                        changes.isEmpty() ? null : changes.getFirst(),
                        "ASSESSMENT_STALE",
                        field
                                ? "Cần đánh giá lại kế hoạch sau khi dữ liệu cánh đồng thay đổi."
                                : "Đánh giá cần thực hiện lại sau khi dữ liệu drone thay đổi.",
                        now);
            }
            if (released) {
                notifyManager(
                        plan, null, "DRONE_RELEASED", "Đã giải phóng giữ chỗ. Cần lập lại kế hoạch cho lượt bay.", now);
            }
        }
    }

    private void revokeFieldApprovals(PlannedFlight plan, String reason, UUID actor, Instant now) {
        jdbc.sql("""
                UPDATE flight_approvals SET revoked_at = :now, revoked_by = :actor, revocation_reason = :reason
                WHERE record_id = :record AND plan_version = :version AND revoked_at IS NULL
                """)
                .param("now", Timestamp.from(now))
                .param("actor", actor)
                .param("reason", reason)
                .param("record", plan.recordId())
                .param("version", plan.planVersion())
                .update();
    }

    private List<PlannedFlight> plans(UUID target, boolean byProfile, boolean byField, boolean lock) {
        return jdbc.sql(PLANS + (lock ? " FOR UPDATE OF r" : ""))
                .param("target", target)
                .param("byProfile", byProfile)
                .param("byField", byField)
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
