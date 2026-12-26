package com.fivebros.backend.notification;

import java.util.UUID;

import jakarta.validation.constraints.*;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.notification.InternalNotificationService.Notification;

@Validated
@RestController
@RequestMapping("/api/v1/internal-notifications")
public class InternalNotificationController {
    private final InternalNotificationService notifications;

    public InternalNotificationController(InternalNotificationService notifications) {
        this.notifications = notifications;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('MANAGER', 'EXPERT', 'ADMIN')")
    public PageResponse<Notification> list(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @AuthenticationPrincipal Jwt jwt) {
        return notifications.list(UUID.fromString(jwt.getSubject()), page, size);
    }

    @PostMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('MANAGER', 'EXPERT', 'ADMIN')")
    public void markRead(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        notifications.markRead(UUID.fromString(jwt.getSubject()), id);
    }
}
