package com.fivebros.backend.ticket.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.area.dto.CustomerFieldDtos.CustomerField;
import com.fivebros.backend.area.dto.PolygonGeometry;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.ticket.MissionSlot;
import com.fivebros.backend.ticket.TicketStatus;

public final class TicketDtos {
    private TicketDtos() {}

    public enum Kind {
        FIELD_REQUEST,
        MISSION_REQUEST
    }

    public enum FieldAction {
        @JsonAlias("ADD_FIELD")
        ADD,
        @JsonAlias("EDIT_FIELD")
        UPDATE,
        @JsonAlias("DEACTIVATE_FIELD")
        DEACTIVATE
    }

    public enum Action {
        SUBMIT,
        START_REVIEW,
        REQUEST_INFORMATION,
        PROVIDE_INFORMATION,
        ACCEPT,
        REJECT,
        ASSIGN,
        /** Manager đã tiếp nhận lấy lại phiếu đang giao cho người khác. */
        RECALL,
        /** Expert gửi ý kiến nội bộ và trả phiếu về Manager phụ trách. */
        RETURN_TO_MANAGER,
        PROPOSE_CHANGE,
        ACCEPT_CHANGE,
        REQUEST_CHANGES,
        RESOLVE,
        CLOSE,
        REOPEN,
        START_REWORK,
        CANCEL
    }

    public enum Outcome {
        COMPLETED,
        PARTIALLY_COMPLETED,
        NOT_COMPLETED
    }

    /** requestId do client tạo cho mỗi lần bấm; gửi lại cùng mã thì nhận lại phiếu đã tạo. */
    public record CreateDraft(
            @NotNull Kind kind, @NotBlank @Size(max = 500) String title, UUID requestId) {}

    public record Draft(
            @NotNull @PositiveOrZero Long version,
            @NotBlank @Size(max = 500) String title,
            @Valid FieldInput field,
            @Valid MissionInput mission) {}

    public record FieldInput(
            @NotNull FieldAction action,
            UUID targetFieldId,
            @Size(max = 1000) String name,
            @Size(max = 4000) String address,
            @Valid PolygonGeometry boundary,
            @Size(max = 4000) String deactivationReason,

            @DecimalMin("0.000001") @Digits(integer = 18, fraction = 6)
            BigDecimal declaredAreaM2) {}

    public record FieldView(
            FieldAction action,
            UUID targetFieldId,
            String name,
            String address,
            JsonNode boundary,
            BigDecimal areaM2,
            UUID createdFieldId,
            String deactivationReason) {}

    public record SaveFieldProposal(
            @NotNull @PositiveOrZero Long version,
            @NotNull @Valid FieldInput field) {}

    public record ExecuteField(
            @NotNull @PositiveOrZero Long version,
            @PositiveOrZero Long fieldVersion) {}

    public record FieldExecution(CustomerField field, long ticketVersion) {}

    public record MissionInput(
            UUID fieldId,
            UUID missionTypeId,
            @Size(max = 8000) String objective,
            Instant requestedStartAt,
            Instant requestedEndAt,
            JsonNode parameters) {}

    /**
     * requestedDate và requestedSlot là lịch khách muốn khi yêu cầu chỉnh lại đề xuất; không bắt buộc. requestId dùng
     * cho SUBMIT và RECALL.
     */
    public record Command(
            @NotNull @PositiveOrZero Long version,
            @NotNull Action action,
            @Size(max = 8000) String content,
            @Size(max = 4000) String reason,
            UUID recipientId,
            Integer revisionNo,
            Outcome outcome,
            @Valid MissionInput mission,
            @Valid FieldInput field,
            UUID requestId,
            LocalDate requestedDate,
            MissionSlot requestedSlot) {}

    public record CancellationInput(
            @NotNull @PositiveOrZero Long version,
            @NotBlank @Size(max = 4000) String reason) {}

    /** Lý do bắt buộc khi từ chối. */
    public record CancellationDecisionInput(
            @NotNull @PositiveOrZero Long version,
            @NotNull Boolean approve,
            @Size(max = 4000) String reason) {}

    public enum CancellationStatus {
        PENDING,
        APPROVED,
        REJECTED
    }

    public record Cancellation(
            UUID id,
            CancellationStatus status,
            String reason,
            Instant requestedAt,
            Instant decidedAt,
            String decisionReason) {}

    public record Summary(
            UUID id,
            String code,
            String title,
            Kind kind,
            TicketStatus status,
            UUID customerId,
            UUID assignedManagerId,
            UUID currentAssigneeId,
            Instant acceptedAt,
            Instant submittedAt,
            Instant resolvedAt,
            Instant closedAt,
            UUID closedBy,
            String resolutionOutcome,
            String resolutionReason,
            long version,
            @JsonUnwrapped Labels labels) {}

    /**
     * Tên để hiện trên màn hình, cùng cấp với các trường khác của phiếu. Cánh đồng và ngày lấy từ yêu cầu đang có hiệu
     * lực, chưa có thì lấy bản nháp; phiếu thêm cánh đồng mới thì fieldName là tên khách đề nghị. customerTaskReason là
     * nội dung nhân viên yêu cầu; cancellationReason chỉ có khi khách đang chờ quyết định hủy. Khách nhận updatedAt của
     * lần cập nhật khách được thấy, không tính việc giao phiếu nội bộ.
     */
    public record Labels(
            String customerName,
            String assignedManagerName,
            String currentAssigneeName,
            UUID fieldId,
            String fieldName,
            Instant requestedStartAt,
            Instant requestedEndAt,
            Instant updatedAt,
            Role currentAssigneeRole,
            UUID missionTypeId,
            String missionTypeCode,
            String missionTypeName,
            FieldAction fieldAction,
            BigDecimal fieldAreaM2,
            CustomerTask customerTask,
            String customerTaskReason,
            String cancellationReason) {}

    /** Việc phiếu đang chờ khách: bổ sung thông tin, hoặc trả lời đề xuất thay đổi. */
    public enum CustomerTask {
        INFORMATION,
        CHANGE
    }

    /** Cánh đồng của phiếu theo hồ sơ hiện tại, để người xem phiếu không cần quyền đọc danh sách cánh đồng. */
    public record TicketField(
            UUID id, String name, String address, JsonNode boundary, BigDecimal areaM2, boolean active, long version) {}

    /** Manager hoặc Expert chọn được khi giao phiếu; cố ý không kèm email. */
    public record Assignee(UUID id, String name, Role role) {}

    public record Revision(
            int number, String status, MissionInput requirements, FieldInput field, String changeReason) {}

    /** details.submitted là nội dung phiếu đúng lúc khách bấm gửi; khách sửa lại sau đó thì bản này vẫn còn. */
    public record Event(
            UUID id,
            String type,
            UUID actorId,
            String actorName,
            UUID recipientId,
            String recipientName,
            Instant occurredAt,
            String reason,
            JsonNode details) {}

    public record Detail(Summary ticket, FieldView field, List<Revision> revisions, TicketField currentField) {}

    /** Bỏ trống internal là công khai. Khách luôn gửi công khai, Expert luôn gửi nội bộ. */
    public record CommentInput(@NotBlank @Size(max = 8000) String content, Boolean internal) {}

    /** Khách không bao giờ nhận trao đổi có internal = true. */
    public record Comment(
            UUID id, UUID authorId, String authorName, String content, boolean internal, Instant createdAt) {}

    public record Attachment(UUID id, String fileName, long sizeBytes, Instant uploadedAt, boolean removed) {}
}
