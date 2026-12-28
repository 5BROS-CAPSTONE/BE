package com.fivebros.backend.area;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import com.fivebros.backend.account.UserAccountRepository;
import com.fivebros.backend.area.dto.*;
import com.fivebros.backend.area.dto.CustomerFieldDtos.*;
import com.fivebros.backend.audit.AuditCodes.Action;
import com.fivebros.backend.audit.AuditCodes.Entity;
import com.fivebros.backend.audit.AuditService;
import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.planning.FleetPlanImpact;
import com.fivebros.backend.security.Role;

@Service
@Transactional(readOnly = true)
public class AreaService {
    private final FieldRepository fields;
    private final BoundaryService boundaries;
    private final ObjectMapper json;
    private final AuditService audit;
    private final UserAccountRepository users;
    private final FleetPlanImpact impact;
    private final Clock clock;

    public AreaService(
            FieldRepository fields,
            BoundaryService boundaries,
            ObjectMapper json,
            AuditService audit,
            UserAccountRepository users,
            FleetPlanImpact impact,
            Clock clock) {
        this.fields = fields;
        this.boundaries = boundaries;
        this.json = json;
        this.audit = audit;
        this.users = users;
        this.impact = impact;
        this.clock = clock;
    }

    /** Ranh giới đầy đủ quá dài cho nhật ký; giữ kết quả đo và nguồn để đối chiếu. */
    private ObjectNode fieldSnapshot(FieldResponse field) {
        return audit.pick(
                field,
                "customerId",
                "name",
                "description",
                "referenceLatitude",
                "referenceLongitude",
                "boundarySource",
                "perimeterM",
                "areaSource",
                "areaHa");
    }

    public FieldResponse getField(UUID id) {
        return response(findField(id));
    }

    public PageResponse<CustomerField> listCustomerFields(
            UUID customer, Boolean active, String search, int page, int size) {
        String term = search.strip()
                .toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        Specification<Field> filters = (root, query, cb) -> {
            var predicates = new ArrayList<Predicate>();
            predicates.add(
                    customer == null
                            ? cb.isNotNull(root.get("customerId"))
                            : cb.equal(root.get("customerId"), customer));
            if (active != null) {
                predicates.add(active ? cb.isNull(root.get("deactivatedAt")) : cb.isNotNull(root.get("deactivatedAt")));
            }
            predicates.add(cb.like(cb.lower(root.get("name")), "%" + term + "%", '\\'));
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        return PageResponse.from(fields.findAll(filters, paging(page, size)).map(this::customerResponse));
    }

    public CustomerField getCustomerField(UUID id, UUID customer) {
        Field field = findField(id);
        if (customer != null && !customer.equals(field.getCustomerId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "FIELD_NOT_FOUND", "Field was not found");
        }
        return customerResponse(field);
    }

    public DeactivationImpact previewDeactivation(UUID id) {
        findField(id);
        return new DeactivationImpact(impact.fieldInFlight(id), impact.previewField(id));
    }

    @Transactional
    public CustomerField createCustomerField(UUID actor, CreateCustomerField request) {
        Field field = newCustomerField(actor, request.customerId(), request.address(), request.field());
        audit.record(
                actor,
                Entity.FIELD,
                field.getId(),
                Action.CREATE,
                null,
                customerSnapshot(field),
                request.reason().strip());
        return customerResponse(field);
    }

    private Field newCustomerField(UUID actor, UUID customer, String address, CreateFieldRequest request) {
        users.findById(customer)
                .filter(u -> u.isActive() && u.getRoles().contains(Role.CUSTOMER))
                .orElseThrow(() ->
                        new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "An active customer is required"));
        Field field = new Field(customer, actor, clock.instant());
        field.updateAddress(address);
        populateNewField(actor, field, request);
        return fields.saveAndFlush(field);
    }

    @Transactional
    public CustomerField createFromTicket(
            UUID actor,
            UUID ticket,
            UUID customer,
            String name,
            String address,
            PolygonGeometry boundary,
            BigDecimal areaM2) {
        if (name == null || name.isBlank() || name.strip().length() > 160) {
            throw badRequest("INVALID_FIELD_NAME", "Enter a field name of up to 160 characters");
        }
        var request =
                new CreateFieldRequest(name, null, null, null, boundary == null ? areaM2 : null, null, boundary, null);
        Field field = newCustomerField(actor, customer, address, request);
        audit.recordForTicket(
                ticket, actor, Entity.FIELD, field.getId(), Action.CREATE, null, customerSnapshot(field), null);
        return customerResponse(field);
    }

    @Transactional
    public CustomerField updateFromTicket(
            UUID actor,
            UUID ticket,
            UUID customer,
            UUID id,
            Long version,
            String name,
            String address,
            PolygonGeometry boundary,
            BigDecimal areaM2) {
        Field field = lockTicketField(customer, id, version);
        requireActive(field);
        Object before = customerSnapshot(field);
        String nextName = name == null ? field.getName() : name.strip();
        if (nextName.isBlank() || nextName.length() > 160) {
            throw badRequest("INVALID_FIELD_NAME", "Enter a field name of up to 160 characters");
        }
        boolean geometryChanged = false;
        if (boundary != null) {
            geometryChanged = replaceGeometry(field, boundary, null, actor);
        } else if (areaM2 != null
                && (field.getBoundaryGeojson() != null || field.getAreaM2().compareTo(areaM2) != 0)) {
            requireNoFieldFlight(id);
            field.useDeclaredArea(declaredArea(areaM2, AreaUnit.M2));
            geometryChanged = true;
        }
        if (address != null) field.updateAddress(address);
        field.updateProfile(
                nextName,
                field.getDescription(),
                field.getReferenceLatitude(),
                field.getReferenceLongitude(),
                actor,
                clock.instant());
        fields.flush();
        if (geometryChanged) invalidateField(id, false, "FIELD_GEOMETRY_CHANGED", actor);
        audit.recordForTicket(ticket, actor, Entity.FIELD, id, Action.UPDATE, before, customerSnapshot(field), null);
        return customerResponse(field);
    }

    @Transactional
    public CustomerField deactivateFromTicket(
            UUID actor, UUID ticket, UUID customer, UUID id, Long version, String reason, boolean alreadyExecuted) {

        Field field = lockTicketField(customer, id, version);
        Object before = customerSnapshot(field);
        if (!alreadyExecuted || field.getDeactivatedAt() == null) {
            requireActive(field);
            deactivate(field, actor);
        }
        audit.recordForTicket(
                ticket, actor, Entity.FIELD, id, Action.DEACTIVATE_FIELD, before, customerSnapshot(field), reason);
        return customerResponse(field);
    }

    private Field lockTicketField(UUID customer, UUID id, Long version) {
        Field field = lockField(id);
        if (!customer.equals(field.getCustomerId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "FIELD_NOT_FOUND", "Field was not found for this customer");
        }
        checkVersion(field, version);
        return field;
    }

    private void populateNewField(UUID actor, Field field, CreateFieldRequest request) {
        validateCoordinates(request.referenceLatitude(), request.referenceLongitude(), "Reference point");
        BigDecimal declared = declaredArea(request.declaredArea(), request.areaUnit());
        field.updateProfile(
                request.name(),
                request.description(),
                request.referenceLatitude(),
                request.referenceLongitude(),
                actor,
                clock.instant());
        field.declareArea(declared);
        if (request.boundary() != null) {
            applyBoundary(field, request.boundary(), request.boundarySource(), actor);
        } else {
            if (request.boundarySource() != null && request.boundarySource() != BoundarySource.NONE) {
                throw badRequest("INVALID_BOUNDARY", "boundarySource requires a boundary");
            }
            if (declared == null)
                throw badRequest("AREA_REQUIRED", "Supply a positive declared area or a valid boundary");
        }
    }

    @Transactional
    public FieldResponse updateField(UUID actor, UUID id, UpdateFieldRequest request) {
        Field field = lockField(id);
        checkVersion(field, request.version());
        String reason = requireFieldWrite(field, request.reason());
        Object before = customerSnapshot(field);
        validateCoordinates(request.referenceLatitude(), request.referenceLongitude(), "Reference point");
        BigDecimal declared = declaredArea(request.declaredArea(), request.areaUnit());
        boolean useDeclared = Boolean.TRUE.equals(request.useDeclaredArea());
        if (request.boundary() != null && (useDeclared || declared != null))
            throw badRequest("INVALID_BOUNDARY", "Choose a boundary or declared area");

        if (useDeclared && declared == null) throw badRequest("AREA_REQUIRED", "Supply a positive declared area");
        boolean areaChanged = declared != null
                && (field.getAreaSource() == AreaSource.BOUNDARY && useDeclared
                        || field.getAreaM2().compareTo(declared) != 0);
        boolean referenceChanged = !Objects.equals(field.getReferenceLatitude(), request.referenceLatitude())
                || !Objects.equals(field.getReferenceLongitude(), request.referenceLongitude());
        if (declared != null) {
            if (field.getAreaSource() == AreaSource.BOUNDARY) {
                if (!useDeclared) throw badRequest("BOUNDARY_AREA_READ_ONLY", "Area is calculated from the boundary");
                requireNoFieldFlight(id);
                field.useDeclaredArea(declared);
            } else {
                if (areaChanged) requireNoFieldFlight(id);
                field.declareArea(declared);
            }
        }
        boolean boundaryChanged = request.boundary() != null && replaceGeometry(field, request.boundary(), null, actor);
        if (request.address() != null) field.updateAddress(request.address());
        field.updateProfile(
                request.name(),
                request.description(),
                request.referenceLatitude(),
                request.referenceLongitude(),
                actor,
                clock.instant());
        fields.flush();
        if (areaChanged || referenceChanged || boundaryChanged)
            invalidateField(id, false, "FIELD_GEOMETRY_CHANGED", actor);
        audit.record(actor, Entity.FIELD, id, Action.UPDATE, before, customerSnapshot(field), reason);
        return response(field);
    }

    @Transactional
    public FieldResponse replaceBoundary(UUID actor, UUID id, BoundaryRequest request) {
        Field field = lockField(id);
        checkVersion(field, request.version());
        String reason = requireFieldWrite(field, request.reason());
        Object before = customerSnapshot(field);
        boolean changed = replaceGeometry(field, request.boundary(), request.boundarySource(), actor);
        fields.flush();
        if (changed) invalidateField(id, false, "FIELD_GEOMETRY_CHANGED", actor);
        audit.record(actor, Entity.FIELD, id, Action.REPLACE_BOUNDARY, before, customerSnapshot(field), reason);
        return response(field);
    }

    @Transactional
    public CustomerField deactivateField(UUID actor, UUID id, DeactivateField request) {
        Field field = lockField(id);
        checkVersion(field, request.version());
        String reason = requireFieldWrite(field, request.reason());
        Object before = customerSnapshot(field);
        deactivate(field, actor);
        audit.record(actor, Entity.FIELD, id, Action.DEACTIVATE_FIELD, before, customerSnapshot(field), reason);
        return customerResponse(field);
    }

    private boolean replaceGeometry(Field field, PolygonGeometry boundary, BoundarySource source, UUID actor) {
        String previousBoundary = field.getBoundaryGeojson();
        applyBoundary(field, boundary, source, actor);
        boolean changed = !Objects.equals(previousBoundary, field.getBoundaryGeojson());
        if (changed) requireNoFieldFlight(field.getId());
        return changed;
    }

    private void deactivate(Field field, UUID actor) {
        requireNoFieldFlight(field.getId());
        field.deactivate(actor, clock.instant());
        fields.flush();
        invalidateField(field.getId(), true, "FIELD_DEACTIVATED", actor);
    }

    private String requireFieldWrite(Field field, String reason) {
        requireActive(field);
        String cleaned = reason == null || reason.isBlank() ? null : reason.strip();
        if (cleaned == null) {
            throw badRequest("REASON_OR_TICKET_REQUIRED", "Enter a reason for direct changes");
        }
        return cleaned;
    }

    private static void requireActive(Field field) {
        if (field.getDeactivatedAt() != null) {
            throw new ApiException(HttpStatus.CONFLICT, "FIELD_INACTIVE", "The field is inactive");
        }
    }

    private void requireNoFieldFlight(UUID field) {
        if (impact.fieldInFlight(field)) {
            throw new ApiException(HttpStatus.CONFLICT, "AREA_IN_FLIGHT", "A flight is in progress on this field");
        }
    }

    private void invalidateField(UUID field, boolean release, String reason, UUID actor) {
        impact.invalidateField(field, release, reason, actor, clock.instant());
    }

    private CustomerField customerResponse(Field field) {
        return new CustomerField(
                field.getCustomerId(),
                field.getAddressText(),
                field.getDeactivatedAt() == null ? "ACTIVE" : "INACTIVE",
                field.getDeactivatedAt(),
                field.getDeactivatedBy(),
                response(field));
    }

    private Object customerSnapshot(Field field) {
        var snapshot = fieldSnapshot(response(field));
        snapshot.put(
                "customerId",
                field.getCustomerId() == null ? null : field.getCustomerId().toString());
        snapshot.put("address", field.getAddressText());
        snapshot.put("status", field.getDeactivatedAt() == null ? "ACTIVE" : "INACTIVE");
        return snapshot;
    }

    public BoundaryPreview previewBoundary(BoundaryRequest request) {
        boundarySource(request.boundarySource());
        return boundaries.preview(request.boundary());
    }

    private void applyBoundary(Field field, PolygonGeometry boundary, BoundarySource source, UUID actor) {
        BoundarySource resolved = boundarySource(source);
        BoundaryPreview preview = boundaries.preview(boundary);
        field.replaceBoundary(json.writeValueAsString(preview.boundary()), resolved, preview, actor, clock.instant());
    }

    private BoundarySource boundarySource(BoundarySource source) {
        if (source != null && source != BoundarySource.MANUAL_COORDINATES)
            throw badRequest("INVALID_BOUNDARY", "A polygon requires MANUAL_COORDINATES as its source");
        return source == null ? BoundarySource.MANUAL_COORDINATES : source;
    }

    private BigDecimal declaredArea(BigDecimal amount, AreaUnit unit) {
        if (amount == null) {
            if (unit != null) throw badRequest("AREA_REQUIRED", "areaUnit requires declaredArea");
            return null;
        }
        BigDecimal m2 = unit == AreaUnit.HA ? amount.movePointRight(4) : amount;
        if (m2.signum() <= 0 || m2.compareTo(new BigDecimal("999999999999999999.999999")) > 0) {
            throw badRequest("INVALID_AREA", "Declared area is outside the supported m2 range");
        }
        return m2;
    }

    private void validateCoordinates(Double latitude, Double longitude, String label) {
        if (latitude != null || longitude != null) BoundaryService.validatePosition(latitude, longitude, label);
    }

    private void checkVersion(AreaRecord record, Long version) {
        if (version == null) throw badRequest("VERSION_REQUIRED", "Supply the latest version when updating");
        if (version != record.getVersion()) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "Data has changed; reload before updating");
        }
    }

    private Field findField(UUID id) {
        return fields.findById(id)
                .filter(field -> field.getCustomerId() != null)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "FIELD_NOT_FOUND", "Field was not found"));
    }

    private Field lockField(UUID id) {
        return fields.findForUpdate(id)
                .filter(field -> field.getCustomerId() != null)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "FIELD_NOT_FOUND", "Field was not found"));
    }

    private FieldResponse response(Field field) {
        return FieldResponse.from(
                field,
                field.getBoundaryGeojson() == null
                        ? null
                        : json.readValue(field.getBoundaryGeojson(), PolygonGeometry.class));
    }

    private PageRequest paging(int page, int size) {
        return PageRequest.of(
                page, size, Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by("id")));
    }

    private ApiException badRequest(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }
}
