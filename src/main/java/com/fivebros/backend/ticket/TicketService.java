package com.fivebros.backend.ticket;

import static com.fivebros.backend.ticket.TicketRequirements.blank;
import static com.fivebros.backend.ticket.TicketRequirements.invalid;
import static com.fivebros.backend.ticket.TicketStatus.*;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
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
import com.fivebros.backend.common.error.HiddenResourceException;
import com.fivebros.backend.planning.FleetPlanImpact;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.ticket.dto.TicketDtos.*;

@Service
class TicketService {
    private static final Set<TicketStatus> BEFORE_ACCEPTANCE = Set.of(DRAFT, SUBMITTED, UNDER_REVIEW, NEEDS_INFO);
    /** Đổi người xử lý giữa nhân viên: khách không thấy, và làm được cả khi đang chờ quyết định hủy. */
    private static final Set<Action> HANDOFFS = Set.of(Action.ASSIGN, Action.RECALL, Action.RETURN_TO_MANAGER);

    private final TicketRepository tickets;
    private final TicketRevisionRepository revisions;
    private final TicketRequirements requirements;
    private final TicketData data;
    private final ObjectMapper json;
    private final Clock clock;
    private final AuditService audit;
    private final AreaService areas;
    private final TicketAccessService access;
    private final FleetPlanImpact plans;

    TicketService(
            TicketRepository tickets,
            TicketRevisionRepository revisions,
            TicketRequirements requirements,
            TicketData data,
            ObjectMapper json,
            Clock clock,
            AuditService audit,
            AreaService areas,
            TicketAccessService access,
            FleetPlanImpact plans) {
        this.tickets = tickets;
        this.revisions = revisions;
        this.requirements = requirements;
        this.data = data;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.areas = areas;
        this.access = access;
        this.plans = plans;
    }

    @Transactional
    public Summary createDraft(UUID customer, CreateDraft request) {
        return createDraft(customer, customer, request);
    }

    @Transactional(readOnly = true)
    public List<TicketData.CustomerOption> customers() {
        return data.customers("", null);
    }

    @Transactional
    public List<TicketData.CustomerOption> searchCustomers(UUID actor, String phone) {
        var matches = data.customers(phone, null);
        audit.record(
                actor,
                AuditCodes.Entity.ACCOUNT,
                actor,
                "CUSTOMER_LOOKUP",
                null,
                Map.of("matches", matches.size()),
                null);
        return matches;
    }

    @Transactional
    public Summary createForCustomer(UUID actor, UUID customer, CreateDraft request) {
        if (actor.equals(customer) || request.kind() != Kind.FIELD_REQUEST)
            throw TicketRequirements.invalid("Select an active customer for a field ticket");
        return createDraft(actor, customer, request);
    }

    private Summary createDraft(UUID actor, UUID customer, CreateDraft request) {
        if (request.requestId() != null) {
            Ticket existing = tickets.findById(request.requestId()).orElse(null);
            if (existing != null) {
                if (!actor.equals(existing.createdBy)
                        || !customer.equals(existing.customerId)
                        || !request.kind().name().equals(existing.ticketType)) throw duplicateRequest();
                return describe(existing, actor);
            }
        }
        Instant now = now();
        if (!customer.equals(actor) && data.customers("", customer).isEmpty())
            throw TicketRequirements.invalid("Select an active customer");
        data.ensureCustomerProfile(customer);
        Ticket ticket = new Ticket();
        ticket.id = request.requestId() == null ? UUID.randomUUID() : request.requestId();
        ticket.code = data.nextCode(request.kind());
        ticket.title = request.title().strip();
        ticket.ticketType = request.kind().name();
        ticket.source = actor.equals(customer) ? "CUSTOMER" : "MANAGER";
        ticket.status = DRAFT;
        ticket.customerId = customer;
        ticket.createdBy = actor;
        ticket.currentAssigneeId = actor;
        ticket.createdAt = now;
        touch(ticket, actor, now);
        tickets.saveAndFlush(ticket);
        ObjectNode details = json.createObjectNode().put("code", ticket.code).put("toStatus", DRAFT.name());
        data.event(ticket, actor, actor, "DRAFT_CREATED", null, details, now);
        audit(ticket, actor, AuditCodes.Action.CREATE, null, snapshot(ticket), null);
        return describe(ticket, actor);
    }

    @Transactional
    public Summary saveDraft(UUID id, UUID actor, Draft request) {
        Ticket ticket = locked(id, actor, request.version());
        access.requireDraftAuthor(actor, ticket);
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
        touch(ticket, actor, now);
        tickets.flush();
        // Nhật ký chỉ ghi phần nào đã lưu, giữ riêng nội dung nháp của người lập.
        ObjectNode saved = snapshot(ticket);
        saved.put("savedField", request.field() != null).put("savedMission", request.mission() != null);
        audit(ticket, actor, AuditCodes.Action.UPDATE, null, saved, null);
        return describe(ticket, actor);
    }

    @Transactional(readOnly = true)
    public Page<Summary> list(UUID actor, boolean customer, TicketFilter filter, Pageable page) {
        Set<UUID> handedTo = !customer && access.isExpert(actor) ? tickets.findTicketsHandedTo(actor) : null;
        Page<Ticket> found = tickets.findAll(filter.forActor(actor, customer, handedTo), page);
        Map<UUID, Labels> labels = data.labels(found.map(ticket -> ticket.id).getContent(), customer);
        return found.map(ticket -> summaryFor(ticket, labels.get(ticket.id), actor));
    }

    @Transactional(readOnly = true)
    public List<Assignee> assignees(UUID actor) {
        return data.assignees(actor);
    }

    @Transactional(readOnly = true)
    public Detail detail(UUID id, UUID actor, boolean customer) {
        Ticket ticket = visible(id, actor);
        Summary summary = describe(ticket, actor);
        return new Detail(
                summary,
                data.field(id).orElse(null),
                revisions.findByTicketIdOrderByRevisionNo(id).stream()
                        .map(revision -> requirements.view(revision, isMission(ticket)))
                        .toList(),
                data.currentField(summary.labels().fieldId()).orElse(null));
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
        boolean internal = !customer && (Boolean.TRUE.equals(comment.internal()) || access.isExpert(actor));
        Comment added =
                data.addComment(id, actor, customer, internal, comment.content().strip(), clock.instant());
        audit(
                ticket,
                actor,
                AuditCodes.Action.COMMENT,
                null,
                Map.of("commentId", added.id(), "internal", internal),
                null);
        return added;
    }

    @Transactional
    public Summary act(UUID id, UUID actor, Command command) {
        boolean submit = command.action() == Action.SUBMIT && command.requestId() != null;
        if (submit) {
            Ticket sent = tickets.lockById(id).orElseThrow(TicketAccessService::notFound);
            access.requireView(actor, sent);
            if (!actor.equals(sent.createdBy))
                throw new HiddenResourceException(TicketAccessService.notFound(), "TICKET_ACCESS_DENIED");
            // Khách bấm lại khi mạng chậm: phiếu đã gửi rồi nên trả kết quả cũ, không báo lỗi phiên bản.
            if (command.requestId().equals(sent.submitRequestId)) return describe(sent, actor);
        }
        if (command.action() == Action.RECALL && command.requestId() != null) {
            Ticket recalled = tickets.lockById(id).orElseThrow(TicketAccessService::notFound);
            access.requireView(actor, recalled);
            if (data.recalled(id, actor, command.requestId())) return describe(recalled, actor);
        }
        Ticket ticket = locked(id, actor, command.version());
        TicketStatus before = ticket.status;
        ObjectNode auditBefore = snapshot(ticket);
        UUID previousAssignee = ticket.currentAssigneeId;
        Instant now = now();
        ObjectNode event = json.createObjectNode();
        boolean handoff = HANDOFFS.contains(command.action());
        if (!handoff) requireNoPendingCancellation(ticket);
        switch (command.action()) {
            case SUBMIT -> {
                access.requireDraftAuthor(actor, ticket);
                requireStatus(ticket, DRAFT);
                if (!actor.equals(ticket.customerId)
                        && data.customers("", ticket.customerId).isEmpty())
                    throw TicketRequirements.invalid("The customer is no longer active");
                validateSubmission(ticket);
                if (isMission(ticket)) MissionSlot.requireUpcoming(missionDraft(ticket).requestedEndAt, now);
                ticket.status = SUBMITTED;
                event.set("submitted", submittedContent(ticket));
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
                if (ticket.acceptedAt == null) {
                    validateSubmission(ticket);
                    event.set("submitted", submittedContent(ticket));
                }
                returnToLastProcessor(ticket, ticket.acceptedAt == null ? SUBMITTED : IN_PROGRESS);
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
            case ASSIGN -> assign(ticket, actor, command.recipientId());
            case RECALL -> recall(ticket, actor, command, event);
            case RETURN_TO_MANAGER -> returnFromExpert(ticket, actor, command.content(), now);
            case PROPOSE_CHANGE -> proposeChange(ticket, actor, command, event, now);
            case ACCEPT_CHANGE, REQUEST_CHANGES -> respondToChange(ticket, actor, command, event, now);
            case RESOLVE -> resolve(ticket, actor, command, now);
            case CLOSE -> {
                requireCustomer(ticket, actor);
                requireStatus(ticket, RESOLVED);
                if (!isMission(ticket) && Outcome.COMPLETED.name().equals(ticket.resolutionOutcome)) {
                    FieldView proposal = fieldRequest(ticket);
                    if (pendingAddition(proposal)) {
                        CustomerField created = createApprovedField(ticket, actor, proposal);
                        event.put("fieldId", created.field().id().toString());
                    }
                }
                ticket.status = CLOSED;
                ticket.closedAt = now;
                ticket.closedBy = actor;
                ticket.currentAssigneeId = ticket.assignedManagerId;
            }
            case REOPEN -> {
                requireCustomer(ticket, actor);
                requireStatus(ticket, RESOLVED);
                requireText(command.reason(), "Explain what must be done again");
                returnToLastProcessor(ticket, RE_OPEN);
            }
            case START_REWORK -> {
                access.requireProcess(actor, ticket);
                requireStatus(ticket, RE_OPEN);
                ticket.status = IN_PROGRESS;
                event.put("nextWorkflow", isMission(ticket) ? "C2" : "S7");
            }
            case CANCEL -> cancel(ticket, actor, command.reason(), now);
        }
        event.put("fromStatus", before.name()).put("toStatus", ticket.status.name());
        if (command.content() != null) event.put("content", command.content().strip());
        if (command.outcome() != null && command.action() == Action.RESOLVE) {
            event.put("outcome", command.outcome().name());
        }
        touch(ticket, actor, now);
        tickets.flush();
        UUID recipient = Objects.equals(previousAssignee, ticket.currentAssigneeId) ? null : ticket.currentAssigneeId;
        UUID eventId =
                data.event(ticket, actor, recipient, command.action().name(), command.reason(), event, now, !handoff);
        audit(ticket, actor, command.action().name(), auditBefore, snapshot(ticket), command.reason());
        switch (command.action()) {
            case CANCEL -> {
                if (actor.equals(ticket.customerId)) {
                    if (ticket.assignedManagerId != null)
                        data.notifyStaff(ticket, ticket.assignedManagerId, "CUSTOMER_CANCELLED", now);
                } else data.notifyCustomer(ticket, command.action().name(), eventId, now);
            }
            case SUBMIT, ACCEPT, REJECT, REQUEST_INFORMATION, PROPOSE_CHANGE, RESOLVE ->
                data.notifyCustomer(ticket, command.action().name(), eventId, now);
            case ASSIGN, RETURN_TO_MANAGER, REOPEN, ACCEPT_CHANGE, REQUEST_CHANGES, PROVIDE_INFORMATION -> {
                if (recipient != null)
                    data.notifyStaff(ticket, recipient, command.action().name(), now);
            }
            case RECALL -> {
                data.notifyStaff(ticket, previousAssignee, "ASSIGNMENT_RECALLED", now);
                data.notifyStaff(ticket, actor, command.action().name(), now);
            }
            default -> {}
        }
        return describe(ticket, actor);
    }

    private FieldView fieldRequest(Ticket ticket) {
        return data.field(ticket.id).orElseThrow(() -> invalid("Field request details are required"));
    }

    private static boolean pendingAddition(FieldView field) {
        return field.action() == FieldAction.ADD && field.createdFieldId() == null;
    }

    private static void checkAddition(FieldView field) {
        if (field.name() == null
                || field.name().isBlank()
                || field.name().strip().length() > 160
                || field.address() == null
                || field.address().isBlank()
                || (field.boundary() == null && field.areaM2() == null)) {
            throw invalid("Enter a field name up to 160 characters, address and boundary or declared area");
        }
    }

    @Transactional
    public Summary saveFieldProposal(UUID id, UUID actor, SaveFieldProposal request) {
        Ticket ticket = locked(id, actor, request.version());
        requireKind(ticket, Kind.FIELD_REQUEST);
        access.requireProcess(actor, ticket);
        requireStatus(ticket, IN_PROGRESS);
        requireNoPendingCancellation(ticket);
        FieldView previous = fieldRequest(ticket);
        if (!pendingAddition(previous) || request.field().action() != FieldAction.ADD || ticket.acceptedAt == null) {
            throw conflict("An accepted request for a new field is required");
        }
        ObjectNode before = snapshot(ticket);
        requirements.saveField(ticket, request.field());
        FieldView updated = fieldRequest(ticket);
        checkAddition(updated);
        Instant now = now();
        touch(ticket, actor, now);
        tickets.flush();
        ObjectNode changes = json.createObjectNode();
        changes.set("previous", json.valueToTree(previous));
        changes.set("proposal", json.valueToTree(updated));
        data.event(ticket, actor, null, "FIELD_PROPOSAL_SAVED", null, changes, now, false);
        audit(ticket, actor, "FIELD_PROPOSAL_SAVED", before, snapshot(ticket), null);
        return describe(ticket, actor);
    }

    private CustomerField createApprovedField(Ticket ticket, UUID actor, FieldView proposal) {
        var boundary =
                proposal.boundary() == null ? null : json.treeToValue(proposal.boundary(), PolygonGeometry.class);
        CustomerField created = areas.createFromTicket(
                actor, ticket.id, ticket.customerId, proposal.name(), proposal.address(), boundary, proposal.areaM2());
        data.linkCreatedField(ticket.id, created.field().id());
        return created;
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
        if (pendingAddition(proposal)) throw conflict("The customer must approve the result before creating the field");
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
        // Người bấm tiếp nhận chịu trách nhiệm, kể cả khi người khác đã mở xem xét trước đó.
        ticket.assignedManagerId = actor;
        ticket.status = IN_PROGRESS;
    }

    private void assign(Ticket ticket, UUID actor, UUID recipient) {
        access.requireProcess(actor, ticket);
        requireAnyStatus(ticket, UNDER_REVIEW, IN_PROGRESS, RE_OPEN);
        if (data.assignees(actor).stream().noneMatch(person -> person.id().equals(recipient))) {
            throw invalid("Select another active manager or an active expert");
        }
        ticket.currentAssigneeId = recipient;
    }

    /** Trạng thái, kế hoạch và Operator giữ nguyên; không cần người đang giữ phiếu đồng ý. */
    private void recall(Ticket ticket, UUID actor, Command command, ObjectNode event) {
        access.requireAcceptingManager(actor, ticket);
        if (ticket.acceptedAt == null) throw conflict("This ticket has not been accepted yet");
        requireAnyStatus(ticket, IN_PROGRESS, RE_OPEN);
        if (ticket.currentAssigneeId == null) throw conflict("This ticket is not assigned to anyone");
        if (actor.equals(ticket.currentAssigneeId)) throw conflict("You are already processing this ticket");
        requireText(command.reason(), "Explain why you are taking the ticket back");
        ticket.currentAssigneeId = actor;
        if (command.requestId() != null)
            event.put("requestId", command.requestId().toString());
    }

    private void returnFromExpert(Ticket ticket, UUID actor, String opinion, Instant now) {
        access.requireAssignedExpert(actor, ticket);
        requireAnyStatus(ticket, UNDER_REVIEW, IN_PROGRESS, RE_OPEN);
        requireText(opinion, "Enter your professional opinion before returning the ticket");
        data.addComment(ticket.id, actor, false, true, opinion.strip(), now);
        returnToManager(ticket, ticket.status);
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
            boolean schedule = command.requestedDate() != null || command.requestedSlot() != null;
            if (schedule && !isMission(ticket)) throw invalid("A field request has no preferred schedule");
            if (!schedule) requireText(command.content(), "Enter the day, time slot or content you want changed");
            requireText(command.reason(), "Explain the requested changes");
            if (command.requestedDate() != null) {
                MissionSlot.requireNotPast(command.requestedDate(), now);
                event.put("requestedDate", command.requestedDate().toString());
            }
            if (command.requestedSlot() != null) {
                // Chỉ đổi khung giờ thì vẫn là ngày trong đề xuất; ngày đó đã qua thì không phạt.
                LocalDate day = command.requestedDate() != null
                        ? command.requestedDate()
                        : revision.requestedStartAt.atZone(MissionSlot.ZONE).toLocalDate();
                if (command.requestedDate() != null
                        || !day.isBefore(now.atZone(MissionSlot.ZONE).toLocalDate()))
                    MissionSlot.requireUpcoming(command.requestedSlot().endsAt(day), now);
                event.put("requestedSlot", command.requestedSlot().name());
            }
            revision.revisionStatus = RequirementRevisionStatus.REJECTED;
        }
        revision.customerResponse = command.action().name();
        revision.respondedAt = now;
        event.put("revisionNo", revision.revisionNo);
        returnToLastProcessor(ticket, IN_PROGRESS);
    }

    private void resolve(Ticket ticket, UUID actor, Command command, Instant now) {
        access.requireProcess(actor, ticket);
        requireStatus(ticket, IN_PROGRESS);
        requireText(command.content(), "Enter the result to share with the customer");
        if (command.outcome() == null) throw invalid("A resolution outcome is required");
        if (!isMission(ticket) && command.outcome() == Outcome.COMPLETED) {
            FieldView proposal = fieldRequest(ticket);
            if (pendingAddition(proposal)) {
                checkAddition(proposal);
            } else if (!data.fieldExecuted(ticket.id, data.fieldExecutionCycle(ticket.id))) {
                throw conflict("Execute the field work before resolving the ticket as completed");
            }
        }
        if (command.outcome() != Outcome.COMPLETED) requireText(command.reason(), "Explain why work is ending");
        if (isMission(ticket) && data.hasUnfinishedFlight(ticket.id)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FLIGHT_NOT_FINISHED",
                    "Finish or cancel every planned flight before sending the result to the customer");
        }
        ticket.resolutionOutcome = command.outcome().name();
        ticket.resolutionReason = command.reason();
        ticket.resolvedAt = now;
        ticket.resolvedBy = actor;
        handOverToCustomer(ticket, RESOLVED);
    }

    private void cancel(Ticket ticket, UUID actor, String reason, Instant now) {
        if (actor.equals(ticket.customerId)) {
            cancelBeforeAcceptance(ticket, actor, reason);
            return;
        }
        access.requireProcess(actor, ticket);
        requireAnyStatus(ticket, UNDER_REVIEW, IN_PROGRESS, RE_OPEN);
        requireText(reason, "A cancellation reason is required");
        if (isMission(ticket)) cancelFlights(ticket, reason.strip(), actor, now);
        else if (data.fieldWorkRecorded(ticket.id)) {
            throw conflict("Reconcile the field work before cancelling the ticket");
        }
        markCancelled(ticket, reason);
    }

    /** Trả lại lịch của các lượt chưa bay; còn lượt đang bay thì chưa hủy phiếu được. */
    void cancelFlights(Ticket ticket, String reason, UUID actor, Instant now) {
        if (!plans.cancelTicketFlights(ticket.id, reason, actor, now)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "FLIGHT_IN_PROGRESS",
                    "Wait for the flight in progress to finish before cancelling the ticket");
        }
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

    /** Nội dung khách xác nhận khi gửi; giữ trong lịch sử vì bản nháp bị ghi đè khi khách bổ sung. */
    private ObjectNode submittedContent(Ticket ticket) {
        ObjectNode content = json.createObjectNode().put("title", ticket.title);
        if (isMission(ticket)) content.set("mission", json.valueToTree(requirements.input(missionDraft(ticket))));
        else content.set("field", json.valueToTree(data.field(ticket.id).orElseThrow()));
        return content;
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

    /**
     * Khách trả lời xong thì phiếu về người vừa chuyển nó cho khách, không phải Manager phụ trách. Người đó không còn là
     * Manager đang hoạt động thì về Manager phụ trách, để phiếu không kẹt.
     */
    private void returnToLastProcessor(Ticket ticket, TicketStatus status) {
        returnToManager(ticket, status);
        data.lastSentToCustomerBy(ticket.id)
                .filter(access::isActiveManager)
                .ifPresent(manager -> ticket.currentAssigneeId = manager);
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

    private static void requireAnyStatus(Ticket ticket, TicketStatus... allowed) {
        List<TicketStatus> expected = List.of(allowed);
        if (!expected.contains(ticket.status)) throw conflict("This operation requires one of " + expected);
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
                summary(ticket, null, ticket.currentAssigneeId),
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
    Summary describe(Ticket ticket, UUID viewer) {
        return summaryFor(
                ticket,
                data.labels(List.of(ticket.id), viewer.equals(ticket.customerId))
                        .get(ticket.id),
                viewer);
    }

    /** Giao phiếu giữa nhân viên là việc nội bộ: khách chỉ thấy Manager phụ trách, không thấy ai đang giữ phiếu. */
    private static Summary summaryFor(Ticket ticket, Labels labels, UUID viewer) {
        boolean handedInside = viewer.equals(ticket.customerId)
                && ticket.currentAssigneeId != null
                && !viewer.equals(ticket.currentAssigneeId);
        if (!handedInside) return summary(ticket, labels, ticket.currentAssigneeId);
        Labels shown = new Labels(
                labels.customerName(),
                labels.assignedManagerName(),
                labels.assignedManagerName(),
                labels.fieldId(),
                labels.fieldName(),
                labels.requestedStartAt(),
                labels.requestedEndAt(),
                labels.updatedAt(),
                Role.MANAGER,
                labels.missionTypeId(),
                labels.missionTypeCode(),
                labels.missionTypeName(),
                labels.fieldAction(),
                labels.fieldAreaM2(),
                labels.customerTask(),
                labels.customerTaskReason(),
                labels.cancellationReason());
        return summary(ticket, shown, ticket.assignedManagerId);
    }

    private static Summary summary(Ticket ticket, Labels labels, UUID currentAssignee) {
        return new Summary(
                ticket.id,
                ticket.code,
                ticket.title,
                Kind.valueOf(ticket.ticketType),
                ticket.status,
                ticket.customerId,
                ticket.assignedManagerId,
                currentAssignee,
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
