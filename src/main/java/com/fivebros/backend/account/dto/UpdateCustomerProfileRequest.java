package com.fivebros.backend.account.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fivebros.backend.common.validation.PhoneNumber;

public record UpdateCustomerProfileRequest(
        @Schema(example = "HTX Nông nghiệp Phú Thạnh") @NotBlank @Size(max = 160)
        String displayName,

        @Schema(example = "0901234567", description = "Bỏ trống để xoá số điện thoại.")
        @Pattern(regexp = PhoneNumber.PATTERN, message = PhoneNumber.MESSAGE)
        String phone) {}
