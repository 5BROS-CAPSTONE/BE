package com.fivebros.backend.settings;

import java.util.UUID;

import jakarta.validation.Valid;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fivebros.backend.settings.dto.PublicSettingsResponse;
import com.fivebros.backend.settings.dto.SystemSettingsResponse;
import com.fivebros.backend.settings.dto.UpdateSystemSettingsRequest;

@RestController
@RequestMapping("/api/v1/system-settings")
@Tag(name = "Cấu hình hệ thống", description = "CFG-04. Cấu hình của phần mềm, chỉ Admin xem đầy đủ và sửa.")
public class SystemSettingsController {

    private final SystemSettingsService settings;

    public SystemSettingsController(SystemSettingsService settings) {
        this.settings = settings;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('system-setting:read')")
    @Operation(summary = "Xem cấu hình đang áp dụng")
    public SystemSettingsResponse get() {
        return settings.get();
    }

    @PutMapping
    @PreAuthorize("hasAuthority('system-setting:update')")
    @Operation(
            summary = "Sửa cấu hình",
            description = "Có hiệu lực ngay cho lần đăng nhập, link kích hoạt và lần tải tài liệu sau đó; phiên, link "
                    + "và tài liệu đã có giữ nguyên. Cần version mới nhất và lý do.")
    @ApiResponse(responseCode = "409", description = "VERSION_CONFLICT: người khác vừa sửa, tải lại rồi thử lại")
    public SystemSettingsResponse update(
            @Valid @RequestBody UpdateSystemSettingsRequest request, @AuthenticationPrincipal Jwt jwt) {
        return settings.update(UUID.fromString(jwt.getSubject()), request);
    }

    @GetMapping("/public")
    @SecurityRequirements
    @Operation(
            summary = "Tên đơn vị, liên hệ và thông báo bảo trì",
            description = "Không cần đăng nhập. maintenanceMessage là null khi không bảo trì.")
    public ResponseEntity<PublicSettingsResponse> getPublic() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings.getPublic());
    }
}
