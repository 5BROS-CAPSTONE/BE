package com.fivebros.backend.account.dto;

/** Luật số điện thoại dùng chung cho hồ sơ khách hàng. Chuỗi rỗng được chấp nhận và lưu thành null. */
final class PhoneNumber {

    static final String PATTERN = "^$|^\\+?[0-9][0-9 .-]{6,18}[0-9]$";
    static final String MESSAGE = "Số điện thoại chỉ gồm chữ số, dấu cách, dấu chấm, gạch nối, có thể bắt đầu bằng +";

    private PhoneNumber() {}
}
