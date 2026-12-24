package com.fivebros.backend.mission;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.fivebros.backend.mission.dto.AvailableMissionTypeResponse;
import com.fivebros.backend.mission.dto.ChangeMissionTypeStatusRequest;
import com.fivebros.backend.mission.dto.CreateMissionTypeRequest;
import com.fivebros.backend.mission.dto.MissionTypeResponse;
import com.fivebros.backend.mission.dto.UpdateCapabilitiesRequest;
import com.fivebros.backend.mission.dto.UpdateMissionTypeRequest;

@RestController
@RequestMapping("/api/v1/mission-types")
@Tag(
        name = "Loại nhiệm vụ",
        description =
                "CFG-01, CFG-02. Admin khai báo loại nhiệm vụ, Expert đặt năng lực drone cần có, Manager chỉ xem.")
public class MissionTypeController {

    private final MissionTypeService types;

    public MissionTypeController(MissionTypeService types) {
        this.types = types;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('mission-type:read')")
    @Operation(summary = "Danh sách loại nhiệm vụ, gồm cả loại đã ngưng")
    public List<MissionTypeResponse> list() {
        return types.list();
    }

    @GetMapping("/available")
    @PreAuthorize("isAuthenticated()")
    @Operation(
            summary = "Loại nhiệm vụ đang dùng, để chọn khi tạo phiếu",
            description = "Mọi vai trò đã đăng nhập, gồm khách hàng. requiredFields là các khóa phải có trong "
                    + "parameters của phiếu; cánh đồng, mục tiêu và ngày mong muốn thì luôn bắt buộc.")
    public List<AvailableMissionTypeResponse> listAvailable() {
        return types.listAvailable();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('mission-type:create')")
    @Operation(summary = "Thêm loại nhiệm vụ", description = "Mã không đổi được sau khi tạo.")
    @ApiResponse(responseCode = "409", description = "MISSION_TYPE_CODE_EXISTS")
    public MissionTypeResponse create(
            @Valid @RequestBody CreateMissionTypeRequest request, @AuthenticationPrincipal Jwt jwt) {
        return types.create(UUID.fromString(jwt.getSubject()), request);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('mission-type:update')")
    @Operation(summary = "Sửa loại nhiệm vụ", description = "Không đụng tới năng lực drone. Cần version và lý do.")
    @ApiResponse(responseCode = "409", description = "VERSION_CONFLICT")
    public MissionTypeResponse update(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateMissionTypeRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return types.update(UUID.fromString(jwt.getSubject()), id, request);
    }

    @PutMapping("/{id}/status")
    @PreAuthorize("hasAuthority('mission-type:update')")
    @Operation(
            summary = "Ngưng hoặc dùng lại loại nhiệm vụ",
            description = "Ngưng thì khách không chọn được cho phiếu mới. Không xoá dữ liệu.")
    @ApiResponse(responseCode = "409", description = "VERSION_CONFLICT")
    public MissionTypeResponse changeStatus(
            @PathVariable UUID id,
            @Valid @RequestBody ChangeMissionTypeStatusRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return types.changeStatus(UUID.fromString(jwt.getSubject()), id, request);
    }

    @PutMapping("/{id}/capabilities")
    @PreAuthorize("hasAuthority('mission-type:update-capabilities')")
    @Operation(
            summary = "Đặt năng lực drone cần có",
            description = "Chỉ Expert. Thay toàn bộ danh sách; danh sách rỗng là chưa yêu cầu năng lực nào.")
    @ApiResponse(responseCode = "409", description = "VERSION_CONFLICT")
    public MissionTypeResponse updateCapabilities(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateCapabilitiesRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return types.updateCapabilities(UUID.fromString(jwt.getSubject()), id, request);
    }
}
