package com.fivebros.backend.account.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fivebros.backend.account.AccountStatus;

public record UpdateUserRequest(
        @NotBlank @Email @Size(max = 254) String email,
        @NotBlank @Size(max = 120) String fullName,

        @Schema(
                description =
                        "Bỏ trường này để giữ trạng thái. DISABLED khóa đăng nhập; ACTIVE kích hoạt tài khoản đã được cấp role.")
        AccountStatus status,

        @Schema(description = "Lý do khóa hoặc mở khóa, ghi vào nhật ký. Bỏ qua khi trạng thái không đổi.")
        @Size(max = 500)
        String reason) {
    @Override
    public String toString() {
        return "UpdateUserRequest[status=" + status + ", profile=REDACTED]";
    }
}
