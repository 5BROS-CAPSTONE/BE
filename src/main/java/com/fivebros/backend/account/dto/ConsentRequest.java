package com.fivebros.backend.account.dto;

import java.util.Set;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

/** Câu trả lời của khách trên popup xin đồng ý. Chỉ nhận loại thông tin, không nhận nội dung cá nhân. */
public record ConsentRequest(
        @NotNull Boolean agreed,
        @NotEmpty Set<@NotNull Item> items,
        @Min(0) @Max(10) int fileCount) {

    public enum Item {
        FILE,
        FIELD_ADDRESS,
        FIELD_LOCATION,
        FULL_NAME,
        DISPLAY_NAME,
        PHONE
    }

    @AssertTrue(message = "fileCount must match the FILE item")
    public boolean isFileCountConsistent() {
        return items == null || items.contains(Item.FILE) == (fileCount > 0);
    }
}
