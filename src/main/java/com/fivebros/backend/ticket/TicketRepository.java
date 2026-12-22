package com.fivebros.backend.ticket;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface TicketRepository extends JpaRepository<Ticket, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Ticket t where t.id = :id")
    Optional<Ticket> lockById(@Param("id") UUID id);

    Page<Ticket> findByCustomerId(UUID customerId, Pageable pageable);

    @Query("""
            select t from Ticket t where t.assignedManagerId = :actor or t.currentAssigneeId = :actor
            or (t.assignedManagerId is null and t.status = com.fivebros.backend.ticket.TicketStatus.SUBMITTED)
            """)
    Page<Ticket> findManagerQueue(@Param("actor") UUID actor, Pageable pageable);
}
