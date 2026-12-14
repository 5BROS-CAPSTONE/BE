package com.fivebros.backend.ticket;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface TicketRevisionRepository extends JpaRepository<TicketRequirementRevision, TicketRequirementRevision.Key> {
    Optional<TicketRequirementRevision> findByTicketIdAndRevisionStatus(
            UUID ticketId, RequirementRevisionStatus revisionStatus);

    List<TicketRequirementRevision> findByTicketIdOrderByRevisionNo(UUID ticketId);

    @Query("select coalesce(max(r.revisionNo), 0) from TicketRequirementRevision r where r.ticketId = :ticketId")
    int lastRevisionNumber(UUID ticketId);
}
