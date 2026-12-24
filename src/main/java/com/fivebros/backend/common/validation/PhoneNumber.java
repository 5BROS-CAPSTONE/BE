package com.fivebros.backend.common.validation;

/** Luật số điện thoại dùng chung. Chuỗi rỗng được chấp nhận và lưu thành null. */
public final class PhoneNumber {

    public static final String PATTERN = "^$|^\\+?[0-9][0-9 .-]{6,18}[0-9]$";
    public static final String MESSAGE =
            "Số điện thoại chỉ gồm chữ số, dấu cách, dấu chấm, gạch nối, có thể bắt đầu bằng +";

    private PhoneNumber() {}
}
