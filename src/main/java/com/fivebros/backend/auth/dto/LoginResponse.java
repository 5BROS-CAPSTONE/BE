package com.fivebros.backend.auth.dto;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fivebros.backend.account.dto.UserResponse;

public record LoginResponse(
        String accessToken,
        String tokenType,
        long expiresIn,
        Instant expiresAt,

        @Schema(description = "Gửi vào POST /auth/refresh để lấy access token mới. Mỗi refresh token chỉ dùng một lần.")
        String refreshToken,

        @Schema(description = "Mốc tối đa của phiên. Qua mốc này phải đăng nhập lại; gia hạn không dời mốc.")
        Instant refreshExpiresAt,

        UserResponse user) {
    @Override
    public String toString() {
        return "LoginResponse[token=REDACTED]";
    }
}
