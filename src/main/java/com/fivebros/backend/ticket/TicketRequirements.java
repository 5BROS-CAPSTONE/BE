package com.fivebros.backend.ticket;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.fivebros.backend.area.BoundaryService;
import com.fivebros.backend.area.dto.BoundaryPreview;
import com.fivebros.backend.area.dto.PolygonGeometry;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.mission.RequiredField;
import com.fivebros.backend.ticket.dto.TicketDtos.FieldAction;
import com.fivebros.backend.ticket.dto.TicketDtos.FieldInput;
import com.fivebros.backend.ticket.dto.TicketDtos.FieldView;
import com.fivebros.backend.ticket.dto.TicketDtos.MissionInput;
import com.fivebros.backend.ticket.dto.TicketDtos.Revision;

@Component
class TicketRequirements {
    private static final List<RequiredField> AMOUNTS =
            List.of(RequiredField.SPRAY_VOLUME, RequiredField.WATER_VOLUME, RequiredField.FERTILIZER_MASS);

    private final TicketData data;
    private final TicketRevisionRepository revisions;
    private final BoundaryService boundaries;
    private final ObjectMapper json;

    TicketRequirements(
            TicketData data, TicketRevisionRepository revisions, BoundaryService boundaries, ObjectMapper json) {
        this.data = data;
        this.revisions = revisions;
        this.boundaries = boundaries;
        this.json = json;
    }

    void saveField(Ticket ticket, FieldInput input) {
        data.saveField(ticket.id, input, validateField(ticket, input));
    }

    private BoundaryPreview validateField(Ticket ticket, FieldInput input) {
        FieldView old = data.field(ticket.id).orElse(null);
        if (old != null
                && old.action() != null
                && (old.action() != input.action() || !Objects.equals(old.targetFieldId(), input.targetFieldId()))) {
            throw invalid("The saved field action and target cannot be changed");
        }
        if (input.action() == FieldAction.ADD) {
            if (input.targetFieldId() != null) throw invalid("An ADD request cannot select an existing field");
        } else {
            requireOwnedActiveField(ticket, input.targetFieldId());
        }
        if (input.declaredAreaM2() != null && input.boundary() != null) {
            throw invalid("Choose either a polygon or a declared area for the S7 request");
        }
        boolean edits = input.name() != null
                || input.address() != null
                || input.boundary() != null
                || input.declaredAreaM2() != null;
        if (input.action() == FieldAction.DEACTIVATE && edits
                || input.action() != FieldAction.DEACTIVATE && input.deactivationReason() != null) {
            throw invalid("The request contains fields that do not apply to the selected action");
        }
        if (input.name() != null && input.name().isBlank()
                || input.address() != null && input.address().isBlank()) {
            throw invalid("A supplied field name or address must have content");
        }
        return input.boundary() == null ? null : boundaries.preview(input.boundary());
    }

    void validateFieldSubmission(Ticket ticket) {
        validateCustomerFieldSubmission(
                ticket, data.field(ticket.id).orElseThrow(() -> invalid("Field request details are required")));
    }

    private void validateCustomerFieldSubmission(Ticket ticket, FieldView request) {
        if (request.action() == null) throw invalid("The field action is required");
        boolean needsDocument;
        if (request.action() == FieldAction.ADD) {
            if (blank(request.name())
                    || blank(request.address())
                    || request.boundary() == null && request.areaM2() == null) {
                throw invalid("Enter a name, address and a boundary or declared area");
            }
            needsDocument = true;
        } else {
            var current = requireOwnedActiveField(ticket, request.targetFieldId());
            if (request.action() == FieldAction.DEACTIVATE) {
                if (blank(request.deactivationReason())) throw invalid("Enter a deactivation reason");
                return;
            }
            if (blank(request.name())
                    && blank(request.address())
                    && request.boundary() == null
                    && request.areaM2() == null) {
                throw invalid("Enter at least one proposed field change");
            }
            needsDocument = request.boundary() != null
                    ? !sameBoundary(current.boundary(), request.boundary())
                    : request.areaM2() != null
                            && (current.boundary() != null
                                    || current.declaredAreaM2() == null
                                    || request.areaM2().compareTo(current.declaredAreaM2()) != 0);
        }
        if (needsDocument && data.documentCount(ticket.id, ticket.customerId) == 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "LAND_DOCUMENT_REQUIRED", "Attach a valid land document");
        }
    }

    private TicketData.CustomerFieldGeometry requireOwnedActiveField(Ticket ticket, UUID field) {
        if (field == null) throw invalid("Select an active field you own");
        return data.ownedActiveField(field, ticket.customerId)
                .orElseThrow(() -> invalid("Select an active field you own"));
    }

    private boolean sameBoundary(String current, JsonNode proposed) {
        if (current == null) return false;
        var a = json.readValue(current, PolygonGeometry.class).coordinates().getFirst();
        var b = json.treeToValue(proposed, PolygonGeometry.class).coordinates().getFirst();
        if (a.size() != b.size()) return false;
        int count = a.size() - 1;
        int start = a.indexOf(b.getFirst());
        if (start < 0 || start >= count) return false;
        for (int i = 0; i < count; i++) {
            if (!a.get((start + i) % count).equals(b.get(i))) return false;
        }
        return true;
    }

    TicketRequirementRevision saveDraft(Ticket ticket, MissionInput input, Instant now) {
        validateMissionReferences(ticket, input);
        TicketRequirementRevision revision = find(ticket, RequirementRevisionStatus.DRAFT)
                .orElseGet(() -> newRevision(ticket, ticket.customerId, now));
        copy(input, revision);
        return revisions.save(revision);
    }

    TicketRequirementRevision propose(Ticket ticket, MissionInput input, UUID actor, String reason, Instant now) {
        validateMissionSubmission(ticket, input);
        requireBookableIfMoved(ticket, RequirementRevisionStatus.APPLIED, input, now);
        TicketRequirementRevision revision = pendingRevision(ticket, actor, reason, now);
        copy(input, revision);
        return revisions.save(revision);
    }

    TicketRequirementRevision proposeField(Ticket ticket, FieldInput input, UUID actor, String reason, Instant now) {
        validateField(ticket, input);
        FieldInput current = currentField(ticket);
        var proposed = new FieldInput(
                input.action(),
                input.targetFieldId(),
                orCurrent(input.name(), current.name()),
                orCurrent(input.address(), current.address()),
                input.declaredAreaM2() == null ? orCurrent(input.boundary(), current.boundary()) : null,
                orCurrent(input.deactivationReason(), current.deactivationReason()),
                input.boundary() == null ? orCurrent(input.declaredAreaM2(), current.declaredAreaM2()) : null);
        TicketRequirementRevision revision = pendingRevision(ticket, actor, reason, now);
        revision.fieldId = input.targetFieldId();
        revision.termsSnapshot = json.writeValueAsString(proposed);
        return revisions.save(revision);
    }

    void recordAcceptedField(Ticket ticket, UUID actor, Instant now) {
        FieldInput current = currentField(ticket);
        TicketRequirementRevision revision = newRevision(ticket, ticket.customerId, now);
        revision.fieldId = current.targetFieldId();
        revision.termsSnapshot = json.writeValueAsString(current);
        revision.revisionStatus = RequirementRevisionStatus.APPLIED;
        revision.appliedBy = actor;
        revision.appliedAt = now;
        revisions.save(revision);
    }

    FieldInput fieldInput(TicketRequirementRevision revision) {
        return json.readValue(revision.termsSnapshot, FieldInput.class);
    }

    private FieldInput currentField(Ticket ticket) {
        FieldView field = data.field(ticket.id).orElseThrow(() -> invalid("Field request details are required"));
        return new FieldInput(
                field.action(),
                field.targetFieldId(),
                field.name(),
                field.address(),
                field.boundary() == null ? null : json.treeToValue(field.boundary(), PolygonGeometry.class),
                field.deactivationReason(),
                field.boundary() == null ? field.areaM2() : null);
    }

    private static <T> T orCurrent(T value, T current) {
        return value == null ? current : value;
    }

    private TicketRequirementRevision pendingRevision(Ticket ticket, UUID actor, String reason, Instant now) {
        TicketRequirementRevision revision = newRevision(ticket, actor, now);
        revision.revisionStatus = RequirementRevisionStatus.WAITING_CUSTOMER;
        revision.changeReason = reason;
        revision.confirmationRequestedBy = actor;
        revision.submittedForConfirmationAt = now;
        return revision;
    }

    void apply(Ticket ticket, TicketRequirementRevision revision, UUID actor, Instant now) {
        find(ticket, RequirementRevisionStatus.APPLIED).ifPresent(current -> {
            current.revisionStatus = RequirementRevisionStatus.SUPERSEDED;
            revisions.flush();
        });
        revision.revisionStatus = RequirementRevisionStatus.APPLIED;
        revision.appliedBy = actor;
        revision.appliedAt = now;
    }

    Optional<TicketRequirementRevision> find(Ticket ticket, RequirementRevisionStatus status) {
        return revisions.findByTicketIdAndRevisionStatus(ticket.id, status);
    }

    Revision view(TicketRequirementRevision revision, boolean mission) {
        return new Revision(
                revision.revisionNo,
                revision.revisionStatus.name(),
                mission ? input(revision) : null,
                mission ? null : fieldInput(revision),
                revision.changeReason);
    }

    MissionInput input(TicketRequirementRevision revision) {
        return new MissionInput(
                revision.fieldId,
                revision.missionTypeId,
                revision.objective,
                revision.requestedStartAt,
                revision.requestedEndAt,
                json.readTree(revision.termsSnapshot));
    }

    /**
     * Chỉ kiểm tra khi đổi lịch: giữ lịch cũ thì không phạt vì phiếu đã chờ xử lý vài hôm. Phiếu đã trễ ngày thì đổi ca
     * trong ngày cũ vẫn được, còn ngày cũ là hôm nay thì ca mới phải còn giờ nhận đặt.
     */
    void requireBookableIfMoved(Ticket ticket, RequirementRevisionStatus current, MissionInput input, Instant now) {
        if (input.requestedStartAt() == null) return;
        LocalDate day = input.requestedStartAt().atZone(MissionSlot.ZONE).toLocalDate();
        TicketRequirementRevision saved = find(ticket, current).orElse(null);
        boolean sameDay = saved != null
                && saved.requestedStartAt != null
                && saved.requestedStartAt.atZone(MissionSlot.ZONE).toLocalDate().equals(day);
        boolean sameSlot = input.requestedEndAt() == null
                || (saved != null && input.requestedEndAt().equals(saved.requestedEndAt));
        if (sameDay && (sameSlot || day.isBefore(now.atZone(MissionSlot.ZONE).toLocalDate()))) return;
        if (input.requestedEndAt() == null) MissionSlot.requireNotPast(day, now);
        else MissionSlot.requireUpcoming(input.requestedEndAt(), now);
    }

    void validateMissionSubmission(Ticket ticket, MissionInput input) {
        if (input.fieldId() == null
                || input.missionTypeId() == null
                || blank(input.objective())
                || input.requestedStartAt() == null
                || input.requestedEndAt() == null) {
            throw invalid("Field, mission type, objective, preferred date and time slot are required");
        }
        MissionSlot.requireSlot(input.requestedStartAt(), input.requestedEndAt());
        validateMissionReferences(ticket, input);
        JsonNode schema =
                data.missionSchema(input.missionTypeId()).orElseThrow(() -> invalid("Select an active mission type"));
        JsonNode parameters = input.parameters() == null || input.parameters().isNull()
                ? json.createObjectNode()
                : input.parameters();
        validateParameters(schema, parameters);
    }

    private void validateMissionReferences(Ticket ticket, MissionInput input) {
        if (input.fieldId() != null && !data.eligibleField(input.fieldId(), ticket.customerId)) {
            throw invalid("Select an active field owned by the customer");
        }
        if (input.missionTypeId() != null
                && data.missionSchema(input.missionTypeId()).isEmpty()) {
            throw invalid("Select an active mission type");
        }
        if (input.requestedEndAt() != null
                && (input.requestedStartAt() == null || input.requestedEndAt().isBefore(input.requestedStartAt()))) {
            throw invalid("The preferred date range is invalid");
        }
        if (input.parameters() != null
                && !input.parameters().isNull()
                && !input.parameters().isObject()) {
            throw invalid("Mission parameters must be an object");
        }
    }

    private void validateParameters(JsonNode schema, JsonNode parameters) {
        if (!schema.isObject()) throw invalid("The mission type has an invalid parameter configuration");
        for (JsonNode required : schema.path("required")) {
            if (!required.isTextual()) throw invalid("The mission type has an invalid required parameter");
            String name = required.asString();
            JsonNode value = parameters.path(name);
            if (value.isMissingNode()
                    || value.isNull()
                    || value.isTextual() && value.asString().isBlank()) {
                throw invalid("Required mission parameter is missing: " + name);
            }
        }
        for (RequiredField amount : AMOUNTS) {
            JsonNode value = parameters.path(amount.key());
            if (!value.isMissingNode()
                    && !value.isNull()
                    && (!value.isNumber() || value.decimalValue().signum() <= 0)) {
                throw invalid("The amount must be a number greater than 0: " + amount.key());
            }
        }
        parameters
                .properties()
                .forEach(entry -> validateParameter(
                        entry.getKey(),
                        entry.getValue(),
                        schema.path("properties").path(entry.getKey())));
    }

    private void validateParameter(String name, JsonNode value, JsonNode rule) {
        if (rule.isMissingNode()) return;
        boolean valid =
                switch (rule.path("type").asString("")) {
                    case "" -> true;
                    case "string" -> value.isTextual();
                    case "boolean" -> value.isBoolean();
                    case "integer" -> value.isIntegralNumber();
                    case "number" -> value.isNumber();
                    case "array" -> value.isArray();
                    case "object" -> value.isObject();
                    default -> false;
                };
        if (rule.path("enum").isArray()) {
            boolean found = false;
            for (JsonNode candidate : rule.path("enum")) {
                found |= candidate.equals(value);
            }
            valid &= found;
        }
        if (value.isNumber()) {
            valid &= !rule.path("minimum").isNumber()
                    || value.decimalValue().compareTo(rule.path("minimum").decimalValue()) >= 0;
            valid &= !rule.path("maximum").isNumber()
                    || value.decimalValue().compareTo(rule.path("maximum").decimalValue()) <= 0;
        }
        if (!valid) throw invalid("Invalid mission parameter: " + name);
    }

    private TicketRequirementRevision newRevision(Ticket ticket, UUID actor, Instant now) {
        var revision = new TicketRequirementRevision();
        revision.ticketId = ticket.id;
        revision.revisionNo = revisions.lastRevisionNumber(ticket.id) + 1;
        revision.proposedBy = actor;
        revision.proposedAt = now;
        revision.revisionStatus = RequirementRevisionStatus.DRAFT;
        return revision;
    }

    private void copy(MissionInput input, TicketRequirementRevision target) {
        target.fieldId = input.fieldId();
        target.missionTypeId = input.missionTypeId();
        target.objective = input.objective();
        target.requestedStartAt = input.requestedStartAt();
        target.requestedEndAt = input.requestedEndAt();
        target.termsSnapshot = json.writeValueAsString(
                input.parameters() == null || input.parameters().isNull()
                        ? json.createObjectNode()
                        : input.parameters());
    }

    static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TICKET_REQUIREMENTS", message);
    }
}
