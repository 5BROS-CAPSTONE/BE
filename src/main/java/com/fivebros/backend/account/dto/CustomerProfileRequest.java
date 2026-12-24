package com.fivebros.backend.account.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fivebros.backend.common.validation.PhoneNumber;

/** Thông tin hồ sơ khách hàng gửi kèm khi tạo tài khoản CUSTOMER. */
public record CustomerProfileRequest(
        @Schema(
                example = "HTX Nông nghiệp Phú Thạnh",
                description = "Tên hiển thị trên phiếu và trang trại. Để trống thì lấy họ và tên của tài khoản.")
        @Size(max = 160)
        String displayName,

        @Schema(example = "0901234567", description = "Không bắt buộc. Chữ số, dấu cách, dấu chấm, gạch nối, + ở đầu.")
        @Pattern(regexp = PhoneNumber.PATTERN, message = PhoneNumber.MESSAGE)
        String phone) {}
