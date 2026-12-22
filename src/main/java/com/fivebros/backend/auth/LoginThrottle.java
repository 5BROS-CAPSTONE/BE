package com.fivebros.backend.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.fivebros.backend.audit.AuditCodes.Action;
import com.fivebros.backend.audit.AuditCodes.Entity;
import com.fivebros.backend.audit.AuditEventRepository;
import com.fivebros.backend.common.error.ApiException;

/**
 * Chặn dò mật khẩu (AUTH-07): sai {@value #MAX_FAILURES} lần trong {@link #WINDOW} thì email đó tạm không đăng nhập
 * được. Đếm từ các dòng LOGIN_FAILED trong nhật ký, nên không cần bảng riêng và đúng cả khi chạy nhiều instance.
 *
 * <p>Email không tồn tại cũng bị chặn y như email thật, để không lộ email nào có tài khoản. Lần thử bị chặn không
 * được tính tiếp, nên lệnh chặn luôn tự hết.
 */
@Component
public class LoginThrottle {

    public static final int MAX_FAILURES = 5;
    public static final Duration WINDOW = Duration.ofMinutes(15);
    static final String BAD_CREDENTIALS = "BAD_CREDENTIALS";

    /** Sau các việc này thì bắt đầu đếm lại từ đầu. */
    private static final Set<String> RESETS =
            Set.of(Action.LOGIN, Action.ACTIVATE, Action.RESET_PASSWORD, Action.UNLOCK);

    private final AuditEventRepository events;
    private final Clock clock;

    public LoginThrottle(AuditEventRepository events, Clock clock) {
        this.events = events;
        this.clock = clock;
    }

    void check(String email, Optional<UUID> accountId) {
        // Cùng khóa với AuthService.recordFailedLogin: mã tài khoản nếu có, không thì chính email.
        String key = accountId.map(UUID::toString).orElse(email);
        Instant since = clock.instant().minus(WINDOW);
        Instant lastReset = events.lastOccurrence(Entity.ACCOUNT, key, RESETS);
        if (lastReset != null && lastReset.isAfter(since)) {
            since = lastReset;
        }
        if (events.countSince(Entity.ACCOUNT, key, Action.LOGIN_FAILED, BAD_CREDENTIALS, since) >= MAX_FAILURES) {
            throw new ApiException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "TOO_MANY_LOGIN_ATTEMPTS",
                    "Too many failed sign-in attempts; try again in 15 minutes");
        }
    }
}
