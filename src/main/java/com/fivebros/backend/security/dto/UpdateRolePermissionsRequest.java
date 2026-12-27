package com.fivebros.backend.security.dto;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fivebros.backend.security.Role;

public record UpdateRolePermissionsRequest(
        @NotEmpty @Size(max = 6) List<@NotNull @Valid RolePermissions> roles,

        @Schema(description = "Lý do thay đổi, ghi vào nhật ký") @NotBlank @Size(max = 300)
        String reason) {

    public record RolePermissions(
            @NotNull Role role,

            @Schema(description = "Toàn bộ quyền của vai trò sau khi lưu") @NotNull @Size(max = 100)
            List<@NotBlank String> permissions,

            @NotNull @PositiveOrZero Long version) {}
}
