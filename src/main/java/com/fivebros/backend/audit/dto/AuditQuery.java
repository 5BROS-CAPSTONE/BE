package com.fivebros.backend.audit.dto;

import java.time.Instant;
import java.util.UUID;

/** Bộ lọc nhật ký. Trường null nghĩa là không lọc theo trường đó. */
public record AuditQuery(
        String search,
        UUID actorId,
        UUID involving,
        String entityType,
        String entityKey,
        String actionCode,
        Instant from,
        Instant to) {}
