package com.fivebros.backend.account;

import java.util.List;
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

import com.fivebros.backend.security.RolePermissionService;
import com.fivebros.backend.security.dto.RoleResponse;
import com.fivebros.backend.security.dto.UpdateRolePermissionsRequest;

@RestController
@RequestMapping("/api/v1/roles")
@Tag(name = "Roles", description = "Danh sách role và quyền trong hệ thống")
public class RoleController {

    private final RolePermissionService roles;

    public RoleController(RolePermissionService roles) {
        this.roles = roles;
    }

    @GetMapping
    @Operation(summary = "Danh sách role và permission", description = "Admin.")
    @PreAuthorize("hasAuthority('user:assign-roles')")
    public List<RoleResponse> list() {
        return roles.list();
    }

    @PutMapping("/permissions")
    @PreAuthorize("hasAuthority('user:assign-roles')")
    @Operation(
            summary = "Chỉnh quyền của vai trò nhân viên",
            description = "Admin. Gửi toàn bộ quyền sau khi sửa của từng vai trò kèm version và lý do. "
                    + "Có hiệu lực từ lần gọi API kế tiếp của người đang đăng nhập. Chỉ đổi được các quyền trong "
                    + "adjustablePermissions; ADMIN và CUSTOMER bị khóa.")
    @ApiResponse(
            responseCode = "400",
            description =
                    "ROLE_NOT_ADJUSTABLE, PERMISSION_LOCKED, PERMISSION_DEPENDENCY, UNKNOWN_PERMISSION, NO_CHANGES")
    @ApiResponse(responseCode = "409", description = "VERSION_CONFLICT: người khác vừa sửa, tải lại rồi thử lại")
    public List<RoleResponse> update(
            @Valid @RequestBody UpdateRolePermissionsRequest request, @AuthenticationPrincipal Jwt jwt) {
        return roles.update(UUID.fromString(jwt.getSubject()), request);
    }
}
