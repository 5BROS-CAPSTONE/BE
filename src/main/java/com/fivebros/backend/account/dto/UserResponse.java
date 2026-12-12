package com.fivebros.backend.account.dto;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fivebros.backend.account.AccountStatus;
import com.fivebros.backend.account.CustomerProfile;
import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;

public record UserResponse(
        UUID id,
        String email,
        String fullName,
        Set<Role> roles,
        AccountStatus status,
        Instant createdAt,
        Instant updatedAt,

        @Schema(description = "Chỉ có với tài khoản CUSTOMER; null với tài khoản nhân viên.")
        CustomerProfileResponse customerProfile,

        @Schema(
                description =
                        "true khi khách hàng chưa dùng link kích hoạt để tự đặt mật khẩu; luôn false với nhân viên.")
        boolean activationPending) {

    public static UserResponse from(UserAccount user, CustomerProfile profile, boolean activationPending) {
        return new UserResponse(
                user.getId(),
                user.getEmail(),
                user.getFullName(),
                user.getRoles(),
                user.getStatus(),
                user.getCreatedAt(),
                user.getUpdatedAt(),
                CustomerProfileResponse.from(profile),
                profile != null && activationPending);
    }
}
