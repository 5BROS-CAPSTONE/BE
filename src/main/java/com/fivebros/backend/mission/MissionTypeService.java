package com.fivebros.backend.mission;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import com.fivebros.backend.audit.AuditCodes.Action;
import com.fivebros.backend.audit.AuditCodes.Entity;
import com.fivebros.backend.audit.AuditService;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.mission.dto.AvailableMissionTypeResponse;
import com.fivebros.backend.mission.dto.ChangeMissionTypeStatusRequest;
import com.fivebros.backend.mission.dto.CreateMissionTypeRequest;
import com.fivebros.backend.mission.dto.MissionTypeDetails;
import com.fivebros.backend.mission.dto.MissionTypeResponse;
import com.fivebros.backend.mission.dto.OperatingParameter;
import com.fivebros.backend.mission.dto.UpdateCapabilitiesRequest;
import com.fivebros.backend.mission.dto.UpdateMissionTypeRequest;

@Service
@Transactional(readOnly = true)
public class MissionTypeService {

    private final MissionTypeRepository types;
    private final AuditService audit;
    private final ObjectMapper json;

    public MissionTypeService(MissionTypeRepository types, AuditService audit, ObjectMapper json) {
        this.types = types;
        this.audit = audit;
        this.json = json;
    }

    public List<MissionTypeResponse> list() {
        return types.findAllByOrderByNameAscCodeAsc().stream()
                .map(this::describe)
                .toList();
    }

    public List<AvailableMissionTypeResponse> listAvailable() {
        return types.findByActiveTrueOrderByNameAscCodeAsc().stream()
                .map(type -> new AvailableMissionTypeResponse(
                        type.id, type.code, type.name, type.description, requiredFields(type)))
                .toList();
    }

    @Transactional
    public MissionTypeResponse create(UUID actor, CreateMissionTypeRequest request) {
        if (types.existsByCode(request.code())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "MISSION_TYPE_CODE_EXISTS", "This mission type code is already used");
        }
        MissionType type = new MissionType(request.code());
        apply(type, request);
        MissionTypeResponse created = describe(types.saveAndFlush(type));
        audit.record(actor, Entity.MISSION_TYPE, type.code, Action.CREATE, null, snapshot(created), null);
        return created;
    }

    @Transactional
    public MissionTypeResponse update(UUID actor, UUID id, UpdateMissionTypeRequest request) {
        return change(id, request.version(), actor, Action.UPDATE, request.reason(), type -> apply(type, request));
    }

    @Transactional
    public MissionTypeResponse changeStatus(UUID actor, UUID id, ChangeMissionTypeStatusRequest request) {
        String action = request.active() ? Action.REACTIVATE : Action.DEACTIVATE;
        return change(id, request.version(), actor, action, request.reason(), type -> type.active = request.active());
    }

    @Transactional
    public MissionTypeResponse updateCapabilities(UUID actor, UUID id, UpdateCapabilitiesRequest request) {
        List<String> wanted = request.capabilities().stream()
                .map(value -> value.toUpperCase(Locale.ROOT))
                .toList();
        return change(id, request.version(), actor, Action.UPDATE, request.reason(), type -> {
            type.capabilities.retainAll(wanted);
            type.capabilities.addAll(wanted);
        });
    }

    private MissionTypeResponse change(
            UUID id, Long version, UUID actor, String action, String reason, Consumer<MissionType> edit) {
        MissionType type = types.findById(id)
                .orElseThrow(() ->
                        new ApiException(HttpStatus.NOT_FOUND, "MISSION_TYPE_NOT_FOUND", "Mission type not found"));
        if (!version.equals(type.version)) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "Data has changed; reload before updating");
        }
        Object before = snapshot(describe(type));
        edit.accept(type);
        types.flush();
        MissionTypeResponse after = describe(type);
        audit.record(actor, Entity.MISSION_TYPE, type.code, action, before, snapshot(after), reason.strip());
        return after;
    }

    private void apply(MissionType type, MissionTypeDetails request) {
        if (!request.departureModes().contains(request.defaultDepartureMode())) {
            throw badRequest("DEFAULT_MODE_NOT_SELECTED", "The default departure mode must be one of the chosen modes");
        }
        List<OperatingParameter> parameters = request.operatingParameters().stream()
                .map(item -> new OperatingParameter(
                        item.key(), item.label().strip(), item.unit().strip(), item.value()))
                .toList();
        if (parameters.stream().map(OperatingParameter::key).distinct().count() != parameters.size()) {
            throw badRequest("DUPLICATE_OPERATING_PARAMETER", "Operating parameter names must be unique");
        }
        type.name = request.name().strip();
        type.description =
                request.description() == null || request.description().isBlank()
                        ? null
                        : request.description().strip();
        type.useDepartureModes(request.departureModes(), request.defaultDepartureMode());
        // Giữ nguyên phần properties nếu có, chỉ thay danh sách bắt buộc.
        ObjectNode schema = type.requiredFieldSchema != null
                        && json.readTree(type.requiredFieldSchema) instanceof ObjectNode existing
                ? existing
                : json.createObjectNode();
        schema.set(
                "required",
                json.valueToTree(request.requiredFields().stream().sorted().toList()));
        type.requiredFieldSchema = json.writeValueAsString(schema);
        type.operatingParameters = json.writeValueAsString(parameters);
    }

    private MissionTypeResponse describe(MissionType type) {
        JsonNode parameters = json.readTree(type.operatingParameters);
        List<OperatingParameter> operating = new ArrayList<>();
        // Dòng tạo tay trước khi có API có thể là {} thay vì danh sách.
        if (parameters.isArray()) {
            parameters.forEach(item -> operating.add(json.treeToValue(item, OperatingParameter.class)));
        }
        return new MissionTypeResponse(
                type.id,
                type.code,
                type.name,
                type.description,
                requiredFields(type),
                type.departureModes.keySet().stream().sorted().toList(),
                type.departureModes.entrySet().stream()
                        .filter(Map.Entry::getValue)
                        .map(Map.Entry::getKey)
                        .findFirst()
                        .orElse(null),
                operating,
                type.capabilities.stream().sorted().toList(),
                type.active,
                type.version);
    }

    private List<String> requiredFields(MissionType type) {
        return json.readTree(type.requiredFieldSchema)
                .path("required")
                .valueStream()
                .map(JsonNode::asString)
                .toList();
    }

    private Object snapshot(MissionTypeResponse type) {
        var snapshot = audit.pick(
                type,
                "name",
                "description",
                "requiredFields",
                "departureModes",
                "defaultDepartureMode",
                "capabilities",
                "active");
        snapshot.put(
                "operatingParameters",
                type.operatingParameters().stream()
                        .map(item -> "%s: %s %s"
                                .formatted(item.label(), item.value().toPlainString(), item.unit())
                                .strip())
                        .collect(Collectors.joining(", ")));
        return snapshot;
    }

    private static ApiException badRequest(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }
}
