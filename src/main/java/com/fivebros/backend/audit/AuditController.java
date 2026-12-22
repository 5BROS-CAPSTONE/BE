package com.fivebros.backend.audit;

import java.time.Instant;
import java.util.UUID;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fivebros.backend.audit.dto.AuditEventResponse;
import com.fivebros.backend.audit.dto.AuditQuery;
import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.security.Permission;
import com.fivebros.backend.security.Role;

@Validated
@RestController
@RequestMapping("/api/v1/audit-events")
@Tag(name = "Audit", description = "Nhật ký thao tác toàn hệ thống (AUTH-05). Chỉ đọc; không có API sửa hay xoá.")
public class AuditController {

    private final AuditService audit;

    public AuditController(AuditService audit) {
        this.audit = audit;
    }

    @GetMapping
    @Operation(
            summary = "Tìm và phân trang nhật ký thao tác",
            description =
                    "Admin xem toàn bộ; Manager chỉ xem sự kiện nghiệp vụ (cánh đồng, drone, UAV Profile, phiếu). "
                            + "Mới nhất trước. search khớp mã đối tượng, lý do, email hoặc họ tên người thực hiện. "
                            + "involving lấy cả việc một tài khoản làm lẫn việc người khác làm trên tài khoản đó. "
                            + "actorRole lọc theo vai trò lúc thao tác. "
                            + "from và to là thời điểm ISO-8601, ví dụ 2026-12-12T00:00:00Z.")
    @PreAuthorize("hasAnyAuthority('audit:read', 'audit:read-operations')")
    public PageResponse<AuditEventResponse> list(
            @RequestParam(defaultValue = "") @Size(max = 120) String search,
            @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) UUID involving,
            @RequestParam(required = false) @Size(max = 64) String entityType,
            @RequestParam(required = false) @Size(max = 254) String entityKey,
            @RequestParam(required = false) @Size(max = 64) String actionCode,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) UUID ticketId,
            @RequestParam(required = false) Role actorRole,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            Authentication authentication) {
        boolean everything = authentication.getAuthorities().stream()
                .anyMatch(granted -> Permission.AUDIT_READ.authority().equals(granted.getAuthority()));
        return audit.search(
                new AuditQuery(
                        search,
                        actorId,
                        involving,
                        blankToNull(entityType),
                        blankToNull(entityKey),
                        blankToNull(actionCode),
                        from,
                        to,
                        ticketId,
                        actorRole),
                everything,
                page,
                size);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
