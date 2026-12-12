package com.fivebros.backend.account.dto;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

public record ActivationLinkResponse(
        @Schema(
                description =
                        "Token dùng một lần. FE ghép thành link /kich-hoat#token=...; không lấy lại được lần hai.")
        String token,

        Instant expiresAt) {

    @Override
    public String toString() {
        return "ActivationLinkResponse[token=REDACTED, expiresAt=" + expiresAt + "]";
    }
}
