package com.fivebros.backend.ticket;

import static com.fivebros.backend.ticket.TicketRequirements.blank;
import static com.fivebros.backend.ticket.TicketRequirements.invalid;
import static com.fivebros.backend.ticket.TicketStatus.*;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import com.fivebros.backend.area.AreaService;
import com.fivebros.backend.area.dto.CustomerFieldDtos.CustomerField;
import com.fivebros.backend.area.dto.PolygonGeometry;
import com.fivebros.backend.audit.AuditCodes;
import com.fivebros.backend.audit.AuditService;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.ticket.dto.TicketDtos.*;

@Service
class TicketService {
    private static final Set<TicketStatus> BEFORE_ACCEPTANCE = Set.of(DRAFT, SUBMITTED, UNDER_REVIEW, NEEDS_INFO);

    private final TicketRepository tickets;
    private final TicketRevisionRepository revisions;
    private final TicketRequirements requirements;
    private final TicketData data;
    private final ObjectMapper json;
    private final Clock clock;
    private final AuditService audit;
    private final AreaService areas;
    private final TicketAccessService access;

    TicketService(
            TicketRepository tickets,
            TicketRevisionRepository revisions,
            TicketRequirements requirements,
            TicketData data,
            ObjectMapper json,
            Clock clock,
            AuditService audit,
            AreaService areas,
            TicketAccessService access) {
        this.tickets = tickets;
        this.revisions = revisions;
        this.requirements = requirements;
        this.data = data;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.areas = areas;
        this.access = access;
    }

    @Transactional
    public Summary createDraft(UUID customer, CreateDraft request) {
        if (request.requestId() != null) {
            Ticket existing = tickets.findById(request.requestId()).orElse(null);
            if (existing != null) {
                if (!customer.equals(existing.createdBy)) throw duplicateRequest();
                return describe(existing);
            }
        }
        Instant now = now();
        data.ensureCustomerProfile(customer);
        Ticket ticket = new Ticket();
        ticket.id = request.requestId() == null ? UUID.randomUUID() : request.requestId();
        ticket.code = data.nextCode(request.kind());
        ticket.title = request.title().strip();
        ticket.ticketType = request.kind().name();
        ticket.source = "CUSTOMER";
        ticket.status = DRAFT;
        ticket.customerId = customer;
        ticket.createdBy = customer;
        ticket.currentAssigneeId = customer;
        ticket.createdAt = now;
        touch(ticket, customer, now);
        tickets.saveAndFlush(ticket);
        ObjectNode details = json.createObjectNode().put("code", ticket.code).put("toStatus", DRAFT.name());
        data.event(ticket, customer, customer, "DRAFT_CREATED", null, details, now);
        audit(ticket, customer, AuditCodes.Action.CREATE, null, snapshot(ticket), null);
        return describe(ticket);
    }

    @Transactional
    public Summary saveDraft(UUID id, UUID customer, Draft request) {
        Ticket ticket = locked(id, customer, request.version());
        requireCustomer(ticket, customer);
        boolean supplement = ticket.status == NEEDS_INFO && ticket.acceptedAt == null;
        if (ticket.status != DRAFT && !supplement) {
            throw conflict("Only drafts and requests for pre-acceptance information can be edited here");
        }
        requireNoPendingCancellation(ticket);
        Instant now = now();
        if (request.field() != null) {
            requireKind(ticket, Kind.FIELD_REQUEST);
            requirements.saveField(ticket, request.field());
        }
        if (request.mission() != null) {
            requireKind(ticket, Kind.MISSION_REQUEST);
            if (supplement) {
                requirements.requireBookableIfMoved(ticket, RequirementRevisionStatus.DRAFT, request.mission(), now);
            }
            requirements.saveDraft(ticket, request.mission(), now);
        }
        ticket.title = request.title().strip();
        touch(ticket, customer, now);
        tickets.flush();
        // Manager đọc được nhật ký phiếu nhưng không được xem bản nháp, nên chỉ ghi phần nào đã lưu.
        ObjectNode saved = snapshot(ticket);
        saved.put("savedField", request.field() != null).put("savedMission", request.mission() != null);
        audit(ticket, customer, AuditCodes.Action.UPDATE, null, saved, null);
        return describe(ticket);
    }

    @Transactional(readOnly = true)
    public Page<Summary> list(UUID actor, boolean customer, TicketFilter filter, Pageable page) {
        Page<Ticket> found = tickets.findAll(filter.forActor(actor, customer), page);
        Map<UUID, Labels> labels = data.labels(found.map(ticket -> ticket.id).getContent());
        return found.map(ticket -> summary(ticket, labels.get(ticket.id)));
    }

    @Transactional(readOnly = true)
    public List<AssignableManager> assignableManagers(UUID actor) {
        return data.assignableManagers(actor);
    }

    @Transactional(readOnly = true)
    public Detail detail(UUID id, UUID actor, boolean customer) {
        Ticket ticket = visible(id, actor);
        return new Detail(
                describe(ticket),
                data.field(id).orElse(null),
                revisions.findByTicketIdOrderByRevisionNo(id).stream()
                        .map(revision -> requirements.view(revision, isMission(ticket)))
                        .toList());
    }

    @Transactional(readOnly = true)
    public List<Event> history(UUID id, UUID actor, boolean customer) {
        visible(id, actor);
        return data.events(id, customer);
    }

    @Transactional(readOnly = true)
    public List<Comment> comments(UUID id, UUID actor, boolean customer) {
        visible(id, actor);
        return data.comments(id, customer);
    }

    @Transactional
    public Comment addComment(UUID id, UUID actor, boolean customer, CommentInput comment) {
        Ticket ticket = visible(id, actor);
        Comment added = data.addComment(id, actor, customer, comment.content().strip(), clock.instant());
        audit(ticket, actor, AuditCodes.Action.COMMENT, null, Map.of("commentId", added.id()), null);
        return added;
    }

    @Transactional
    public Summary act(UUID id, UUID actor, Command command) {
        boolean submit = command.action() == Action.SUBMIT && command.requestId() != null;
        if (submit) {
            Ticket sent = tickets.lockById(id).orElseThrow(TicketAccessService::notFound);
            access.requireOwner(actor, sent);
            // Khách bấm lại khi mạng chậm: phiếu đã gửi rồi nên trả kết quả cũ, không báo lỗi phiên bản.
            if (command.requestId().equals(sent.submitRequestId)) return describe(sent);
        }
        Ticket ticket = locked(id, actor, command.version());
        TicketStatus before = ticket.status;
        ObjectNode auditBefore = snapshot(ticket);
        UUID previousAssignee = ticket.currentAssigneeId;
        Instant now = now();
        ObjectNode event = json.createObjectNode();
        requireNoPendingCancellation(ticket);
        switch (command.action()) {
            case SUBMIT -> {
                requireCustomer(ticket, actor);
                requireStatus(ticket, DRAFT);
                validateSubmission(ticket);
                if (isMission(ticket)) MissionSlot.requireBookable(missionDraft(ticket).requestedStartAt, now);
                ticket.status = SUBMITTED;
                ticket.submittedAt = now;
                ticket.submitRequestId = command.requestId();
                ticket.currentAssigneeId = ticket.assignedManagerId;
            }
            case START_REVIEW -> startReview(ticket, actor);
            case REQUEST_INFORMATION -> {
                access.requireProcess(actor, ticket);
                requireAnyStatus(ticket, UNDER_REVIEW, IN_PROGRESS);
                requireText(command.content(), "Specify what the customer must provide");
                handOverToCustomer(ticket, NEEDS_INFO);
            }
            case PROVIDE_INFORMATION -> {
                requireCustomer(ticket, actor);
                requireStatus(ticket, NEEDS_INFO);
                if (requirements
                        .find(ticket, RequirementRevisionStatus.WAITING_CUSTOMER)
                        .isPresent()) {
                    throw conflict("Respond to the pending revision");
                }
                requireText(command.content(), "Provide the requested information");
                if (ticket.acceptedAt == null) validateSubmission(ticket);
                returnToManager(ticket, ticket.acceptedAt == null ? SUBMITTED : IN_PROGRESS);
            }
            case ACCEPT -> accept(ticket, actor, now);
            case REJECT -> {
                access.requireProcess(actor, ticket);
                requireStatus(ticket, UNDER_REVIEW);
                requireText(command.reason(), "A rejection reason is required");
                ticket.status = REJECTED;
                ticket.resolutionOutcome = "REJECTED";
                ticket.resolutionReason = command.reason().strip();
                ticket.currentAssigneeId = null;
            }
            case ASSIGN -> {
                access.requireProcess(actor, ticket);
                requireStatus(ticket, IN_PROGRESS);
                if (command.recipientId() == null || !data.activeManager(command.recipientId())) {
                    throw invalid("Select an active mission manager");
                }
                if (command.recipientId().equals(ticket.currentAssigneeId)) {
                    throw conflict("The ticket is already assigned to that manager");
                }
                ticket.currentAssigneeId = command.recipientId();
            }
            case PROPOSE_CHANGE -> proposeChange(ticket, actor, command, event, now);
            case ACCEPT_CHANGE, REQUEST_CHANGES -> respondToChange(ticket, actor, command, event, now);
            case RESOLVE -> resolve(ticket, actor, command, now);
            case CLOSE -> {
                requireCustomer(ticket, actor);
                requireStatus(ticket, RESOLVED);
                ticket.status = CLOSED;
                ticket.closedAt = now;
                ticket.closedBy = actor;
                ticket.currentAssigneeId = null;
            }
            case REOPEN -> {
                requireCustomer(ticket, actor);
                requireStatus(ticket, RESOLVED);
                requireText(command.reason(), "Explain what must be done again");
                returnToManager(ticket, RE_OPEN);
            }
            case START_REWORK -> {
                access.requireProcess(actor, ticket);
                requireStatus(ticket, RE_OPEN);
                ticket.status = IN_PROGRESS;
                event.put("nextWorkflow", isMission(ticket) ? "C2" : "S7");
            }
            case CANCEL -> cancel(ticket, actor, command.reason());
        }
        event.put("fromStatus", before.name()).put("toStatus", ticket.status.name());
        if (command.content() != null) event.put("content", command.content().strip());
        if (command.outcome() != null && command.action() == Action.RESOLVE) {
            event.put("outcome", command.outcome().name());
        }
        touch(ticket, actor, now);
        tickets.flush();
        UUID recipient = Objects.equals(previousAssignee, ticket.currentAssigneeId) ? null : ticket.currentAssigneeId;
        UUID eventId = data.event(ticket, actor, recipient, command.action().name(), command.reason(), event, now);
        audit(ticket, actor, command.action().name(), auditBefore, snapshot(ticket), command.reason());
        switch (command.action()) {
            case CANCEL -> {
                if (actor.equals(ticket.customerId)) {
                    if (ticket.assignedManagerId != null)
                        data.notifyManager(ticket, ticket.assignedManagerId, "CUSTOMER_CANCELLED", now);
                } else data.notifyCustomer(ticket, command.action().name(), eventId, now);
            }
            case SUBMIT, ACCEPT, REJECT, REQUEST_INFORMATION, PROPOSE_CHANGE, RESOLVE ->
                data.notifyCustomer(ticket, command.action().name(), eventId, now);
            case ASSIGN, REOPEN, ACCEPT_CHANGE, REQUEST_CHANGES, PROVIDE_INFORMATION -> {
                if (recipient != null)
                    data.notifyManager(ticket, recipient, command.action().name(), now);
            }
            default -> {}
        }
        return describe(ticket);
    }

    @Transactional
    public FieldExecution executeField(UUID id, UUID actor, ExecuteField request) {
        Ticket ticket = locked(id, actor, request.version());
        requireKind(ticket, Kind.FIELD_REQUEST);
        access.requireProcess(actor, ticket);
        requireStatus(ticket, IN_PROGRESS);
        if (ticket.acceptedAt == null || ticket.customerId == null)
            throw conflict("Accept the customer's field ticket first");
        FieldView proposal = data.field(id).orElseThrow(() -> invalid("Field request details are required"));
        if (proposal.action() == null) throw invalid("A field action is required");
        long cycle = data.fieldExecutionCycle(id);
        if (data.fieldExecuted(id, cycle)) throw conflict("Field work has already been executed for this resolution");
        CustomerField affected = executeFieldProposal(ticket, actor, request.fieldVersion(), proposal, cycle);
        Instant now = now();
        touch(ticket, actor, now);
        tickets.flush();
        data.event(
                ticket,
                actor,
                null,
                "FIELD_EXECUTED",
                null,
                json.createObjectNode()
                        .put("fieldId", affected.field().id().toString())
                        .put("fieldVersion", affected.field().version())
                        .put("action", proposal.action().name())
                        .put("cycle", cycle),
                now,
                false);
        return new FieldExecution(affected, ticket.version);
    }

    private CustomerField executeFieldProposal(
            Ticket ticket, UUID actor, Long fieldVersion, FieldView proposal, long cycle) {
        var boundary =
                proposal.boundary() == null ? null : json.treeToValue(proposal.boundary(), PolygonGeometry.class);
        if (proposal.action() == FieldAction.ADD) {
            if (proposal.createdFieldId() != null) {
                return areas.updateFromTicket(
                        actor,
                        ticket.id,
                        ticket.customerId,
                        proposal.createdFieldId(),
                        fieldVersion,
                        proposal.name(),
                        proposal.address(),
                        boundary,
                        proposal.areaM2());
            }
            CustomerField created = areas.createFromTicket(
                    actor,
                    ticket.id,
                    ticket.customerId,
                    proposal.name(),
                    proposal.address(),
                    boundary,
                    proposal.areaM2());
            data.linkCreatedField(ticket.id, created.field().id());
            return created;
        }
        UUID field = proposal.targetFieldId();
        if (field == null) throw invalid("A target field is required");
        boolean earlierDeactivation =
                proposal.action() == FieldAction.DEACTIVATE && cycle > 0 && data.fieldExecuted(ticket.id, cycle - 1);
        if (!earlierDeactivation && !data.eligibleField(field, ticket.customerId)) {
            throw invalid("The selected field must be active and belong to this customer");
        }
        if (proposal.action() == FieldAction.DEACTIVATE) {
            return areas.deactivateFromTicket(
                    actor,
                    ticket.id,
                    ticket.customerId,
                    field,
                    fieldVersion,
                    proposal.deactivationReason(),
                    earlierDeactivation);
        }
        return areas.updateFromTicket(
                actor,
                ticket.id,
                ticket.customerId,
                field,
                fieldVersion,
                proposal.name(),
                proposal.address(),
                boundary,
                proposal.areaM2());
    }

    private void startReview(Ticket ticket, UUID actor) {
        access.requireProcess(actor, ticket);
        requireStatus(ticket, SUBMITTED);
        ticket.assignedManagerId = actor;
        ticket.currentAssigneeId = actor;
        ticket.status = UNDER_REVIEW;
    }

    private void accept(Ticket ticket, UUID actor, Instant now) {
        access.requireProcess(actor, ticket);
        requireStatus(ticket, UNDER_REVIEW);
        if (ticket.acceptedAt != null) throw conflict("This ticket has already been accepted");
        validateSubmission(ticket);
        if (isMission(ticket)) requirements.apply(ticket, missionDraft(ticket), actor, now);
        else requirements.recordAcceptedField(ticket, actor, now);
        ticket.acceptedAt = now;
        ticket.acceptedBy = actor;
        ticket.status = IN_PROGRESS;
    }

    private void proposeChange(Ticket ticket, UUID actor, Command command, ObjectNode event, Instant now) {
        access.requireProcess(actor, ticket);
        requireStatus(ticket, IN_PROGRESS);
        if (!isMission(ticket) && data.fieldExecuted(ticket.id, data.fieldExecutionCycle(ticket.id))) {
            throw conflict("Field work has already been executed for this resolution");
        }
        requireText(command.reason(), "Explain the proposed change");
        TicketRequirementRevision revision;
        if (isMission(ticket)) {
            if (command.mission() == null || command.field() != null)
                throw invalid("Supply the proposed mission requirements");
            revision = requirements.propose(ticket, command.mission(), actor, command.reason(), now);
        } else {
            if (command.field() == null || command.mission() != null)
                throw invalid("Supply the proposed field requirements");
            revision = requirements.proposeField(ticket, command.field(), actor, command.reason(), now);
        }
        event.put("revisionNo", revision.revisionNo);
        handOverToCustomer(ticket, NEEDS_INFO);
    }

    private void respondToChange(Ticket ticket, UUID actor, Command command, ObjectNode event, Instant now) {
        requireCustomer(ticket, actor);
        requireStatus(ticket, NEEDS_INFO);
        TicketRequirementRevision revision = requirements
                .find(ticket, RequirementRevisionStatus.WAITING_CUSTOMER)
                .orElseThrow(() -> conflict("There is no pending revision"));
        if (!Objects.equals(command.revisionNo(), revision.revisionNo))
            throw conflict("The pending revision has changed");
        if (command.action() == Action.ACCEPT_CHANGE) {
            if (isMission(ticket)) requirements.validateMissionSubmission(ticket, requirements.input(revision));
            else {
                requirements.saveField(ticket, requirements.fieldInput(revision));
                requirements.validateFieldSubmission(ticket);
            }
            revision.confirmedBy = actor;
            requirements.apply(ticket, revision, actor, now);
        } else {
            requireText(command.content(), "Describe the requested changes");
            requireText(command.reason(), "Explain the requested changes");
            revision.revisionStatus = RequirementRevisionStatus.REJECTED;
        }
        revision.customerResponse = command.action().name();
        revision.respondedAt = now;
        event.put("revisionNo", revision.revisionNo);
        returnToManager(ticket, IN_PROGRESS);
    }

    private void resolve(Ticket ticket, UUID actor, Command command, Instant now) {
        access.requireProcess(actor, ticket);
        requireStatus(ticket, IN_PROGRESS);
        requireText(command.content(), "Enter the result to share with the customer");
        if (command.outcome() == null) throw invalid("A resolution outcome is required");
        if (!isMission(ticket)
                && command.outcome() == Outcome.COMPLETED
                && !data.fieldExecuted(ticket.id, data.fieldExecutionCycle(ticket.id))) {
            throw conflict("Execute the field work before resolving the ticket as completed");
        }
        if (command.outcome() != Outcome.COMPLETED) requireText(command.reason(), "Explain why work is ending");
        ticket.resolutionOutcome = command.outcome().name();
        ticket.resolutionReason = command.reason();
        ticket.resolvedAt = now;
        ticket.resolvedBy = actor;
        handOverToCustomer(ticket, RESOLVED);
    }

    private void cancel(Ticket ticket, UUID actor, String reason) {
        if (actor.equals(ticket.customerId)) {
            cancelBeforeAcceptance(ticket, actor, reason);
            return;
        }
        access.requireProcess(actor, ticket);
        requireAnyStatus(ticket, UNDER_REVIEW, IN_PROGRESS);
        requireText(reason, "A cancellation reason is required");
        if (data.hasWorkToReconcile(ticket.id)) {
            throw conflict("Reconcile the field work or flight records before cancelling the ticket");
        }
        markCancelled(ticket, reason);
    }

    /** Khách tự hủy, kể cả khi phiếu đang ở phía Manager, miễn là chưa ai tiếp nhận. */
    private void cancelBeforeAcceptance(Ticket ticket, UUID actor, String reason) {
        access.requireOwner(actor, ticket);
        requireKind(ticket, Kind.MISSION_REQUEST);
        if (ticket.acceptedAt != null) {
            throw conflict("This ticket has been accepted. Send a cancellation request instead");
        }
        if (!BEFORE_ACCEPTANCE.contains(ticket.status)) throw conflict("This ticket can no longer be cancelled");
        requireText(reason, "A cancellation reason is required");
        markCancelled(ticket, reason);
    }

    static void markCancelled(Ticket ticket, String reason) {
        ticket.resolutionOutcome = "CANCELLED";
        ticket.resolutionReason = reason.strip();
        ticket.currentAssigneeId = null;
        ticket.status = CANCELLED;
    }

    /** Khách đã xin hủy thì Manager phải quyết định trước; bình luận vẫn gửi được. */
    void requireNoPendingCancellation(Ticket ticket) {
        if (data.pendingCancellation(ticket.id).isPresent()) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "CANCELLATION_PENDING",
                    "Decide the customer's cancellation request before doing anything else");
        }
    }

    private void validateSubmission(Ticket ticket) {
        if (isMission(ticket)) {
            requirements.validateMissionSubmission(ticket, requirements.input(missionDraft(ticket)));
        } else {
            requirements.validateFieldSubmission(ticket);
        }
    }

    private TicketRequirementRevision missionDraft(Ticket ticket) {
        return requirements
                .find(ticket, RequirementRevisionStatus.DRAFT)
                .orElseThrow(() -> invalid("Mission requirements are required"));
    }

    Ticket locked(UUID id, UUID actor, long version) {
        Ticket ticket = tickets.lockById(id).orElseThrow(TicketAccessService::notFound);
        access.requireView(actor, ticket);
        if (ticket.version != version) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "Reload the ticket before changing it");
        }
        return ticket;
    }

    Ticket visible(UUID id, UUID actor) {
        Ticket ticket = tickets.findById(id).orElseThrow(TicketAccessService::notFound);
        access.requireView(actor, ticket);
        return ticket;
    }

    private static void handOverToCustomer(Ticket ticket, TicketStatus status) {
        if (ticket.customerId == null) throw conflict("The ticket has no customer to receive it");
        ticket.currentAssigneeId = ticket.customerId;
        ticket.status = status;
    }

    private static void returnToManager(Ticket ticket, TicketStatus status) {
        if (ticket.assignedManagerId == null) throw conflict("The ticket has no assigned manager");
        ticket.currentAssigneeId = ticket.assignedManagerId;
        ticket.status = status;
    }

    /** Khách sở hữu phiếu và phiếu đang chờ chính khách xử lý. */
    private void requireCustomer(Ticket ticket, UUID actor) {
        access.requireOwner(actor, ticket);
        if (!actor.equals(ticket.currentAssigneeId)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "TICKET_ACCESS_DENIED", "This ticket is not waiting for the customer");
        }
    }

    static void requireKind(Ticket ticket, Kind kind) {
        if (!kind.name().equals(ticket.ticketType)) throw invalid("This operation is for " + kind);
    }

    private static void requireStatus(Ticket ticket, TicketStatus expected) {
        if (ticket.status != expected) throw conflict("This operation requires " + expected);
    }

    private static void requireAnyStatus(Ticket ticket, TicketStatus first, TicketStatus second) {
        if (ticket.status != first && ticket.status != second) {
            throw conflict("This operation requires " + first + " or " + second);
        }
    }

    static void requireText(String value, String message) {
        if (blank(value)) throw invalid(message);
    }

    private static boolean isMission(Ticket ticket) {
        return Kind.MISSION_REQUEST.name().equals(ticket.ticketType);
    }

    /** Ghi vào nhật ký hệ thống; nội dung trao đổi chi tiết vẫn nằm ở ticket_events và ticket_messages. */
    void audit(Ticket ticket, UUID actor, String action, Object before, Object after, String reason) {
        audit.recordForTicket(ticket.id, actor, AuditCodes.Entity.TICKET, ticket.id, action, before, after, reason);
    }

    ObjectNode snapshot(Ticket ticket) {
        return audit.pick(
                summary(ticket, null),
                "code",
                "kind",
                "status",
                "assignedManagerId",
                "currentAssigneeId",
                "resolutionOutcome");
    }

    static void touch(Ticket ticket, UUID actor, Instant now) {
        ticket.updatedBy = actor;
        ticket.updatedAt = now;
    }

    Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static ApiException duplicateRequest() {
        return new ApiException(HttpStatus.CONFLICT, "REQUEST_ID_USED", "Use a new request ID");
    }

    /** Phiếu kèm tên để trả ra API; gọi sau khi đã flush. */
    Summary describe(Ticket ticket) {
        return summary(ticket, data.labels(List.of(ticket.id)).get(ticket.id));
    }

    private static Summary summary(Ticket ticket, Labels labels) {
        return new Summary(
                ticket.id,
                ticket.code,
                ticket.title,
                Kind.valueOf(ticket.ticketType),
                ticket.status,
                ticket.customerId,
                ticket.assignedManagerId,
                ticket.currentAssigneeId,
                ticket.acceptedAt,
                ticket.submittedAt,
                ticket.resolvedAt,
                ticket.closedAt,
                ticket.closedBy,
                ticket.resolutionOutcome,
                ticket.resolutionReason,
                ticket.version,
                labels);
    }

    static ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT, "TICKET_STATE_CONFLICT", message);
    }
}
