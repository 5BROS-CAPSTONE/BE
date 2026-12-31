package com.fivebros.backend.live;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1/me/events")
public class LiveUpdateController {

    private final LiveUpdates updates;
    private final Clock clock;

    public LiveUpdateController(LiveUpdates updates, Clock clock) {
        this.updates = updates;
        this.clock = clock;
    }

    @GetMapping(produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(
            summary = "Nghe báo tin khi phiếu có thay đổi (SSE)",
            description = "Sự kiện ready khi đã nối; tickets khi một phiếu người này được xem vừa đổi. Tin không kèm "
                    + "nội dung, nhận tin thì gọi lại API cần xem. Đường nối đóng khi access token hết hạn.")
    @ApiResponse(responseCode = "200", description = "Đường nối đang mở")
    public ResponseEntity<SseEmitter> open(@AuthenticationPrincipal Jwt jwt) {
        Duration lifetime = Duration.between(clock.instant(), jwt.getExpiresAt());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                // Máy chủ trung gian không được gom tin lại rồi mới gửi.
                .header("X-Accel-Buffering", "no")
                .body(updates.open(UUID.fromString(jwt.getSubject()), lifetime));
    }
}
