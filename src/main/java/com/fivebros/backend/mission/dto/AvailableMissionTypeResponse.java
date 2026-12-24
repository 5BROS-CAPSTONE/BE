package com.fivebros.backend.mission.dto;

import java.util.List;
import java.util.UUID;

/** Đủ để khách chọn loại và biết phải khai gì; không gồm tham số tác nghiệp và năng lực drone. */
public record AvailableMissionTypeResponse(
        UUID id, String code, String name, String description, List<String> requiredFields) {}
