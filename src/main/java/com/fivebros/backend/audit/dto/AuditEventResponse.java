package com.fivebros.backend.audit.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.audit.AuditEvent;
import com.fivebros.backend.security.Role;

/**
 * Một dòng nhật ký kèm thông tin người thực hiện hiện tại. actorId null là thao tác không gắn với tài khoản nào
 * (đăng nhập sai email, migration dữ liệu).
 */
public record AuditEventResponse(
        UUID id,
        UUID actorId,
        String actorEmail,
        String actorName,
        /** Vai trò lúc thao tác; null với dòng ghi trước khi có cột này. */
        Role actorRole,
        /** Vai trò hiện tại của tài khoản. */
        List<Role> actorRoles,
        UUID ticketId,
        String entityType,
        String entityKey,
        String actionCode,
        JsonNode before,
        JsonNode after,
        String reason,
        Instant occurredAt) {

    public static AuditEventResponse from(AuditEvent event, UserAccount actor, JsonNode before, JsonNode after) {
        return new AuditEventResponse(
                event.getId(),
                event.getActorId(),
                actor == null ? null : actor.getEmail(),
                actor == null ? null : actor.getFullName(),
                event.getActorRole(),
                actor == null ? List.of() : actor.getRoles().stream().sorted().toList(),
                event.getTicketId(),
                event.getEntityType(),
                event.getEntityKey(),
                event.getActionCode(),
                before,
                after,
                event.getReason(),
                event.getOccurredAt());
    }
}
