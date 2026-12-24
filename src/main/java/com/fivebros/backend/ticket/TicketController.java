package com.fivebros.backend.ticket;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;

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
@PreAuthorize("hasAnyRole('CUSTOMER', 'MANAGER')")
public class TicketController {
    private final TicketService tickets;

    public TicketController(TicketService tickets) {
        this.tickets = tickets;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('CUSTOMER')")
    public Summary create(@Valid @RequestBody CreateDraft request, JwtAuthenticationToken actor) {
        return tickets.createDraft(actorId(actor), request);
    }

    @GetMapping
    public PageResponse<Summary> list(
            JwtAuthenticationToken actor,
            @PageableDefault(sort = "createdAt", direction = org.springframework.data.domain.Sort.Direction.DESC)
                    Pageable page) {
        return PageResponse.from(tickets.list(actorId(actor), isCustomer(actor), page));
    }

    @GetMapping("/{id}")
    public Detail detail(@PathVariable UUID id, JwtAuthenticationToken actor) {
        return tickets.detail(id, actorId(actor), isCustomer(actor));
    }

    @PutMapping("/{id}/draft")
    @PreAuthorize("hasRole('CUSTOMER')")
    public Summary saveDraft(@PathVariable UUID id, @Valid @RequestBody Draft request, JwtAuthenticationToken actor) {
        return tickets.saveDraft(id, actorId(actor), request);
    }

    @PostMapping("/{id}/actions")
    public Summary act(@PathVariable UUID id, @Valid @RequestBody Command command, JwtAuthenticationToken actor) {
        return tickets.act(id, actorId(actor), isCustomer(actor), command);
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

    static UUID actorId(JwtAuthenticationToken actor) {
        return UUID.fromString(actor.getToken().getSubject());
    }

    static boolean isCustomer(JwtAuthenticationToken actor) {
        return actor.getAuthorities().stream().anyMatch(authority -> "ROLE_CUSTOMER".equals(authority.getAuthority()));
    }
}
