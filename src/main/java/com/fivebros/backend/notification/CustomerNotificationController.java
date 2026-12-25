package com.fivebros.backend.notification;

import java.util.UUID;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.notification.CustomerNotificationService.Notification;
import com.fivebros.backend.notification.CustomerNotificationService.UnreadCount;

/** BS-07. Khách chỉ thấy thông báo của chính mình. */
@Validated
@RestController
@RequestMapping("/api/v1/me/notifications")
@PreAuthorize("hasRole('CUSTOMER')")
public class CustomerNotificationController {
    private final CustomerNotificationService notifications;

    public CustomerNotificationController(CustomerNotificationService notifications) {
        this.notifications = notifications;
    }

    @GetMapping
    public PageResponse<Notification> list(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @AuthenticationPrincipal Jwt jwt) {
        return notifications.list(UUID.fromString(jwt.getSubject()), page, size);
    }

    @GetMapping("/unread-count")
    public UnreadCount unread(@AuthenticationPrincipal Jwt jwt) {
        return notifications.unread(UUID.fromString(jwt.getSubject()));
    }

    @PostMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markRead(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        notifications.markRead(UUID.fromString(jwt.getSubject()), id);
    }
}
