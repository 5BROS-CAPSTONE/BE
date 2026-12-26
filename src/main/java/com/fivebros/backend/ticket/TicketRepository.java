package com.fivebros.backend.ticket;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface TicketRepository extends JpaRepository<Ticket, UUID>, JpaSpecificationExecutor<Ticket> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Ticket t where t.id = :id")
    Optional<Ticket> lockById(@Param("id") UUID id);

    /** Những phiếu từng giao cho người này, để Expert còn xem lại sau khi đã trả ý kiến. */
    @Query(value = """
            SELECT DISTINCT event.ticket_id FROM public.ticket_events event
            WHERE event.recipient_id = :recipientId AND event.event_type = 'ASSIGN'
            """, nativeQuery = true)
    Set<UUID> findTicketsHandedTo(@Param("recipientId") UUID recipientId);

    /** Operator của phiên bản kế hoạch mới nhất; đổi Operator thì người cũ mất quyền ngay. */
    @Query(value = """
            SELECT plan.operator_id FROM public.flight_plan_versions plan
            WHERE plan.record_id = :recordId
            ORDER BY plan.plan_version DESC
            LIMIT 1
            """, nativeQuery = true)
    Optional<UUID> findAssignedOperator(@Param("recordId") UUID recordId);

    @Query(value = """
            SELECT EXISTS (
                SELECT 1 FROM public.flight_plan_versions plan
                WHERE plan.ticket_id = :ticketId AND plan.operator_id = :operatorId
                  AND plan.plan_version = (
                      SELECT max(latest.plan_version) FROM public.flight_plan_versions latest
                      WHERE latest.record_id = plan.record_id))
            """, nativeQuery = true)
    boolean hasRecordAssignedTo(@Param("ticketId") UUID ticketId, @Param("operatorId") UUID operatorId);
}
