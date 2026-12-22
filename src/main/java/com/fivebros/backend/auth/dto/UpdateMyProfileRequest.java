package com.fivebros.backend.auth.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fivebros.backend.account.dto.UpdateCustomerProfileRequest;

/** Phần hồ sơ người dùng tự sửa được. Email, vai trò và trạng thái chỉ Admin đổi, nên không có ở đây. */
public record UpdateMyProfileRequest(
        @Schema(example = "Nguyễn Văn An") @NotBlank @Size(max = 120)
        String fullName,

        @Schema(description = "Chỉ dành cho tài khoản CUSTOMER. Bỏ trường này để giữ nguyên hồ sơ khách hàng.") @Valid
        UpdateCustomerProfileRequest customerProfile) {
    @Override
    public String toString() {
        return "UpdateMyProfileRequest[REDACTED]";
    }
}
