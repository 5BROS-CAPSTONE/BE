package com.fivebros.backend.ticket;

import static com.fivebros.backend.ticket.TicketService.*;
import static com.fivebros.backend.ticket.TicketStatus.*;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import com.fivebros.backend.audit.AuditCodes;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.planning.FleetPlanImpact;
import com.fivebros.backend.ticket.dto.TicketDtos.*;

/**
 * S8-Huy sau khi đã tiếp nhận: khách gửi yêu cầu, phiếu giữ nguyên trạng thái và người xử lý cho tới khi Manager quyết
 * định. Hủy trước khi tiếp nhận thì làm ngay, xem {@link TicketService#act}.
 */
@Service
class TicketCancellations {
    private static final Set<TicketStatus> CANCELLABLE = Set.of(IN_PROGRESS, NEEDS_INFO, RE_OPEN);

    private final TicketService tickets;
    private final TicketRepository repository;
    private final TicketRequirements requirements;
    private final TicketAccessService access;
    private final TicketData data;
    private final FleetPlanImpact plans;
    private final ObjectMapper json;

    TicketCancellations(
            TicketService tickets,
            TicketRepository repository,
            TicketRequirements requirements,
            TicketAccessService access,
            TicketData data,
            FleetPlanImpact plans,
            ObjectMapper json) {
        this.tickets = tickets;
        this.repository = repository;
        this.requirements = requirements;
        this.access = access;
        this.data = data;
        this.plans = plans;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<Cancellation> list(UUID id, UUID actor) {
        tickets.visible(id, actor);
        return data.cancellations(id);
    }

    @Transactional
    public Summary request(UUID id, UUID actor, CancellationInput input) {
        Ticket ticket = tickets.locked(id, actor, input.version());
        access.requireOwner(actor, ticket);
        requireKind(ticket, Kind.MISSION_REQUEST);
        if (ticket.acceptedAt == null) throw conflict("This ticket is not accepted yet. Cancel it directly");
        if (!CANCELLABLE.contains(ticket.status)) throw conflict("This ticket can no longer be cancelled");
        tickets.requireNoPendingCancellation(ticket);
        Instant now = tickets.now();
        String reason = input.reason().strip();
        UUID manager = decider(ticket);
        UUID request = UUID.randomUUID();
        ObjectNode before = tickets.snapshot(ticket);
        data.addCancellation(request, ticket, actor, reason, now);
        finish(ticket, actor, manager, AuditCodes.Action.REQUEST_CANCELLATION, request, before, reason, now);
        if (manager != null) data.notifyManager(ticket, manager, "CANCELLATION_REQUESTED", now);
        return tickets.describe(ticket);
    }

    @Transactional
    public Summary decide(UUID id, UUID request, UUID actor, CancellationDecisionInput input) {
        Ticket ticket = tickets.locked(id, actor, input.version());
        // Phiếu có thể đang nằm ở khách, nên không dùng requireProcess theo người đang giữ phiếu.
        if (!actor.equals(decider(ticket))) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "TICKET_NOT_ASSIGNED", "Only the assigned manager can process this ticket");
        }
        Cancellation pending = data.pendingCancellation(id)
                .filter(item -> item.id().equals(request))
                .orElseThrow(() -> conflict("This cancellation request is no longer waiting for a decision"));
        Instant now = tickets.now();
        ObjectNode before = tickets.snapshot(ticket);
        boolean approve = input.approve();
        if (approve) {
            if (!plans.cancelTicketFlights(id, pending.reason(), actor, now)) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "FLIGHT_IN_PROGRESS",
                        "Wait for the flight in progress to finish before cancelling the ticket");
            }
            requirements
                    .find(ticket, RequirementRevisionStatus.WAITING_CUSTOMER)
                    .ifPresent(revision -> revision.revisionStatus = RequirementRevisionStatus.SUPERSEDED);
            markCancelled(ticket, pending.reason());
        } else requireText(input.reason(), "Explain why the cancellation is refused");
        String reason = input.reason() == null || input.reason().isBlank()
                ? null
                : input.reason().strip();
        data.decideCancellation(request, actor, approve, reason, now);
        String action = approve ? AuditCodes.Action.APPROVE_CANCELLATION : AuditCodes.Action.REJECT_CANCELLATION;
        UUID event = finish(ticket, actor, ticket.customerId, action, request, before, reason, now);
        data.notifyCustomer(ticket, action, event, now);
        return tickets.describe(ticket);
    }

    /** Manager đang xử lý; phiếu đang chờ khách trả lời thì là Manager đã tiếp nhận. */
    private static UUID decider(Ticket ticket) {
        boolean withCustomer = ticket.currentAssigneeId == null || ticket.currentAssigneeId.equals(ticket.customerId);
        return withCustomer ? ticket.assignedManagerId : ticket.currentAssigneeId;
    }

    private UUID finish(
            Ticket ticket,
            UUID actor,
            UUID recipient,
            String action,
            UUID request,
            ObjectNode before,
            String reason,
            Instant now) {
        touch(ticket, actor, now);
        repository.flush();
        ObjectNode details = json.createObjectNode()
                .put("cancellationRequestId", request.toString())
                .put("fromStatus", before.path("status").asString())
                .put("toStatus", ticket.status.name());
        UUID event = data.event(ticket, actor, recipient, action, reason, details, now);
        tickets.audit(ticket, actor, action, before, tickets.snapshot(ticket), reason);
        return event;
    }
}
