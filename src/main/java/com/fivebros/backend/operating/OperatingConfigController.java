package com.fivebros.backend.operating;

import java.util.UUID;

import jakarta.validation.Valid;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fivebros.backend.operating.dto.OperatingConfigResponse;
import com.fivebros.backend.operating.dto.UpdateOperatingConfigRequest;

@RestController
@RequestMapping("/api/v1/operating-config")
@Tag(name = "Thiết lập vận hành", description = "CFG-03. Con số an toàn bay: Expert nhập, nhân viên và Admin xem.")
public class OperatingConfigController {

    private final OperatingConfigService configs;

    public OperatingConfigController(OperatingConfigService configs) {
        this.configs = configs;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('operating-config:read')")
    @Operation(
            summary = "Bản đang áp dụng và lịch sử",
            description = "current là null khi Expert chưa nhập lần nào. Lịch sử gồm 50 phiên bản mới nhất.")
    public OperatingConfigResponse get() {
        return configs.get();
    }

    @PutMapping
    @PreAuthorize("hasAuthority('operating-config:update')")
    @Operation(
            summary = "Lưu và áp dụng phiên bản mới",
            description =
                    "Chỉ Expert. Phải gửi đủ mọi số và lý do; bản đang áp dụng chuyển thành bản cũ, không bị sửa.")
    @ApiResponse(responseCode = "409", description = "VERSION_CONFLICT: người khác vừa lưu, tải lại rồi thử lại")
    public OperatingConfigResponse update(
            @Valid @RequestBody UpdateOperatingConfigRequest request, @AuthenticationPrincipal Jwt jwt) {
        return configs.update(UUID.fromString(jwt.getSubject()), request);
    }
}
