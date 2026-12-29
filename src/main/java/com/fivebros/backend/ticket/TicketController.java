package com.fivebros.backend.ticket;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;

import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;

import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.ticket.dto.TicketDtos.*;

@RestController
@RequestMapping("/api/v1/tickets")
@PreAuthorize("hasAnyRole('CUSTOMER', 'MANAGER', 'EXPERT')")
public class TicketController {
    private final TicketService tickets;
    private final TicketCancellations cancellations;

    TicketController(TicketService tickets, TicketCancellations cancellations) {
        this.tickets = tickets;
        this.cancellations = cancellations;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('CUSTOMER')")
    public Summary create(@Valid @RequestBody CreateDraft request, JwtAuthenticationToken actor) {
        return tickets.createDraft(actorId(actor), request);
    }

    @GetMapping("/customers")
    @PreAuthorize("hasRole('MANAGER')")
    public List<TicketData.CustomerOption> customers() {
        return tickets.customers();
    }

    public record Lookup(
            @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.Pattern(regexp = "[0-9]{8,20}")
            String phone) {}

    @PostMapping("/customers/search")
    @PreAuthorize("hasRole('MANAGER')")
    public List<TicketData.CustomerOption> searchCustomers(
            @Valid @RequestBody Lookup request, JwtAuthenticationToken actor) {
        return tickets.searchCustomers(actorId(actor), request.phone());
    }

    @PostMapping("/customers/{customerId}/field-drafts")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('MANAGER')")
    public Summary createForCustomer(
            @PathVariable UUID customerId, @Valid @RequestBody CreateDraft request, JwtAuthenticationToken actor) {
        return tickets.createForCustomer(actorId(actor), customerId, request);
    }

    @GetMapping
    public PageResponse<Summary> list(
            JwtAuthenticationToken actor,
            @RequestParam(required = false) Kind kind,
            @RequestParam(required = false) Set<TicketStatus> status,
            @RequestParam(defaultValue = "false") boolean assignedToMe,
            @RequestParam(required = false) @Size(max = 200) String search,
            @PageableDefault(sort = "createdAt", direction = org.springframework.data.domain.Sort.Direction.DESC)
                    Pageable page) {
        return PageResponse.from(tickets.list(
                actorId(actor), isCustomer(actor), new TicketFilter(kind, status, assignedToMe, search), page));
    }

    @GetMapping("/assignees")
    @PreAuthorize("hasRole('MANAGER')")
    public List<Assignee> assignees(JwtAuthenticationToken actor) {
        return tickets.assignees(actorId(actor));
    }

    @GetMapping("/{id}")
    public Detail detail(@PathVariable UUID id, JwtAuthenticationToken actor) {
        return tickets.detail(id, actorId(actor), isCustomer(actor));
    }

    @PutMapping("/{id}/draft")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'MANAGER')")
    public Summary saveDraft(@PathVariable UUID id, @Valid @RequestBody Draft request, JwtAuthenticationToken actor) {
        return tickets.saveDraft(id, actorId(actor), request);
    }

    @PostMapping("/{id}/actions")
    public Summary act(@PathVariable UUID id, @Valid @RequestBody Command command, JwtAuthenticationToken actor) {
        return tickets.act(id, actorId(actor), command);
    }

    @PostMapping("/{id}/field-proposal")
    @PreAuthorize("hasRole('MANAGER')")
    public Summary saveFieldProposal(
            @PathVariable UUID id, @Valid @RequestBody SaveFieldProposal request, JwtAuthenticationToken actor) {
        return tickets.saveFieldProposal(id, actorId(actor), request);
    }

    @PostMapping("/{id}/field-execution")
    @PreAuthorize("hasRole('MANAGER')")
    public FieldExecution executeField(
            @PathVariable UUID id, @Valid @RequestBody ExecuteField request, JwtAuthenticationToken actor) {
        return tickets.executeField(id, actorId(actor), request);
    }

    @GetMapping("/{id}/history")
    public List<Event> history(@PathVariable UUID id, JwtAuthenticationToken actor) {
        return tickets.history(id, actorId(actor), isCustomer(actor));
    }

    @GetMapping("/{id}/comments")
    public List<Comment> comments(@PathVariable UUID id, JwtAuthenticationToken actor) {
        return tickets.comments(id, actorId(actor), isCustomer(actor));
    }

    @PostMapping("/{id}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    public Comment comment(
            @PathVariable UUID id, @Valid @RequestBody CommentInput request, JwtAuthenticationToken actor) {
        return tickets.addComment(id, actorId(actor), isCustomer(actor), request);
    }

    @GetMapping("/{id}/cancellation-requests")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'MANAGER')")
    public List<Cancellation> cancellations(@PathVariable UUID id, JwtAuthenticationToken actor) {
        return cancellations.list(id, actorId(actor));
    }

    @PostMapping("/{id}/cancellation-requests")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('CUSTOMER')")
    public Summary requestCancellation(
            @PathVariable UUID id, @Valid @RequestBody CancellationInput request, JwtAuthenticationToken actor) {
        return cancellations.request(id, actorId(actor), request);
    }

    @PostMapping("/{id}/cancellation-requests/{requestId}/decision")
    @PreAuthorize("hasRole('MANAGER')")
    public Summary decideCancellation(
            @PathVariable UUID id,
            @PathVariable UUID requestId,
            @Valid @RequestBody CancellationDecisionInput request,
            JwtAuthenticationToken actor) {
        return cancellations.decide(id, requestId, actorId(actor), request);
    }

    static UUID actorId(JwtAuthenticationToken actor) {
        return UUID.fromString(actor.getToken().getSubject());
    }

    static boolean isCustomer(JwtAuthenticationToken actor) {
        return actor.getAuthorities().stream().anyMatch(authority -> "ROLE_CUSTOMER".equals(authority.getAuthority()));
    }
}
