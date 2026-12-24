package com.fivebros.backend.operating.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** current là null khi Expert chưa nhập lần nào. versions xếp mới nhất trước, gồm cả bản đang áp dụng. */
public record OperatingConfigResponse(Version current, List<Version> versions) {

    public record Version(
            UUID id,
            int versionNo,
            OperatingValues values,
            String reason,
            String createdByName,
            Instant activatedAt,
            Instant retiredAt) {}
}
