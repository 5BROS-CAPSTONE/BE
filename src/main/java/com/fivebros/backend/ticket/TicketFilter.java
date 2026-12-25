package com.fivebros.backend.ticket;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.jpa.domain.Specification;

import com.fivebros.backend.ticket.dto.TicketDtos.Kind;

/** Bộ lọc danh sách phiếu. Phạm vi được xem luôn áp trước, bộ lọc chỉ thu hẹp thêm. */
record TicketFilter(Kind kind, Set<TicketStatus> statuses, boolean assignedToMe, String search) {

    Specification<Ticket> forActor(UUID actor, boolean customer) {
        return (ticket, query, where) -> {
            List<Predicate> all = new ArrayList<>();
            if (customer) all.add(where.equal(ticket.get("customerId"), actor));
            else {
                all.add(where.or(
                        where.equal(ticket.get("assignedManagerId"), actor),
                        where.equal(ticket.get("currentAssigneeId"), actor),
                        where.and(
                                where.isNull(ticket.get("assignedManagerId")),
                                where.equal(ticket.get("status"), TicketStatus.SUBMITTED))));
            }
            if (assignedToMe) all.add(where.equal(ticket.get("currentAssigneeId"), actor));
            if (kind != null) all.add(where.equal(ticket.get("ticketType"), kind.name()));
            if (statuses != null && !statuses.isEmpty())
                all.add(ticket.get("status").in(statuses));
            if (search != null && !search.isBlank()) {
                String text = search.strip().toLowerCase(Locale.ROOT);
                all.add(where.or(
                        where.greaterThan(where.locate(where.lower(ticket.get("title")), text), 0),
                        where.greaterThan(where.locate(where.lower(ticket.get("code")), text), 0)));
            }
            return where.and(all.toArray(Predicate[]::new));
        };
    }
}
