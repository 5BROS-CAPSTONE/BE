package com.fivebros.backend.auth;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.account.EmailAddress;
import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.account.UserAccountRepository;
import com.fivebros.backend.account.UserAccountService;
import com.fivebros.backend.audit.AuditCodes.Action;
import com.fivebros.backend.audit.AuditCodes.Entity;
import com.fivebros.backend.audit.AuditService;
import com.fivebros.backend.auth.dto.ChangePasswordRequest;
import com.fivebros.backend.auth.dto.LoginRequest;
import com.fivebros.backend.auth.dto.LoginResponse;
import com.fivebros.backend.auth.dto.PermissionsResponse;
import com.fivebros.backend.auth.dto.RefreshRequest;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.common.validation.PasswordPolicy;
import com.fivebros.backend.config.JwtProperties;
import com.fivebros.backend.security.AccountPrincipal;
import com.fivebros.backend.security.Permission;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.security.RolePermissionService;
import com.fivebros.backend.settings.SystemSettingsService;

@Service
public class AuthService {

    private final AuthenticationManager authenticationManager;
    private final UserAccountRepository users;
    private final UserAccountService accounts;
    private final AuthSessionRepository sessions;
    private final JwtTokenService tokens;
    private final RefreshTokenService refreshTokens;
    private final LoginThrottle throttle;
    private final JwtProperties properties;
    private final SystemSettingsService settings;
    private final PasswordEncoder passwords;
    private final RolePermissionService rolePermissions;
    private final AuditService audit;
    private final Clock clock;

    public AuthService(
            AuthenticationManager authenticationManager,
            UserAccountRepository users,
            UserAccountService accounts,
            AuthSessionRepository sessions,
            JwtTokenService tokens,
            RefreshTokenService refreshTokens,
            LoginThrottle throttle,
            JwtProperties properties,
            SystemSettingsService settings,
            PasswordEncoder passwords,
            RolePermissionService rolePermissions,
            AuditService audit,
            Clock clock) {
        this.authenticationManager = authenticationManager;
        this.users = users;
        this.accounts = accounts;
        this.sessions = sessions;
        this.tokens = tokens;
        this.refreshTokens = refreshTokens;
        this.throttle = throttle;
        this.properties = properties;
        this.settings = settings;
        this.passwords = passwords;
        this.rolePermissions = rolePermissions;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public LoginResponse login(LoginRequest request) {
        try {
            return authenticate(request);
        } catch (AuthenticationException failure) {
            recordFailedLogin(request.email(), LoginThrottle.BAD_CREDENTIALS);
            throw failure;
        } catch (ApiException failure) {
            recordFailedLogin(request.email(), failure.code());
            throw failure;
        }
    }

    /**
     * Ghi lần đăng nhập bị từ chối trong transaction riêng, vì transaction đăng nhập sẽ rollback. Gắn với tài khoản
     * nếu email có thật; không ghi mật khẩu đã nhập.
     */
    private void recordFailedLogin(String rawEmail, String reason) {
        String email = EmailAddress.normalize(rawEmail);
        UUID accountId = users.findByEmail(email).map(UserAccount::getId).orElse(null);
        audit.recordIndependently(
                null,
                Entity.ACCOUNT,
                accountId == null ? email : accountId,
                Action.LOGIN_FAILED,
                Map.of("email", email),
                reason);
    }

    private LoginResponse authenticate(LoginRequest request) {
        String email = EmailAddress.normalize(request.email());
        // Khóa dòng tài khoản trước khi đếm, để nhiều request cùng lúc không cùng lọt qua giới hạn.
        throttle.check(email, users.findByEmailForUpdate(email).map(UserAccount::getId));
        if (request.password().getBytes(StandardCharsets.UTF_8).length > PasswordPolicy.MAX_UTF8_BYTES) {
            throw new BadCredentialsException("Invalid credentials");
        }
        var authentication = authenticationManager.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated(email, request.password()));
        AccountPrincipal principal = (AccountPrincipal) authentication.getPrincipal();
        UserAccount user = users.findByIdForUpdate(principal.id())
                .orElseThrow(() -> new BadCredentialsException("Invalid credentials"));
        // A concurrent admin password reset must not be followed by a session for the old password.
        if (!principal.passwordHash().equals(user.getPasswordHash())) {
            throw new BadCredentialsException("Invalid credentials");
        }
        if (!user.isActive()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_DISABLED", "The account is disabled");
        }
        Instant now = clock.instant();
        var refreshToken = refreshTokens.issue();
        Instant deadline = now.plus(settings.current().sessionMaxAge());
        AuthSession session =
                sessions.save(new AuthSession(user, now, tokenExpiry(now, deadline), refreshToken.hash(), deadline));
        audit.record(user.getId(), Entity.ACCOUNT, user.getId(), Action.LOGIN, null, null, null);
        return response(session, refreshToken.value(), now);
    }

    /** Đổi refresh token lấy access token mới trên cùng một phiên. */
    @Transactional
    public LoginResponse refresh(RefreshRequest request) {
        Instant now = clock.instant();
        AuthSession session = sessions.findByRefreshTokenHashForUpdate(refreshTokens.hash(request.refreshToken()))
                .filter(found -> found.isRefreshableAt(now) && found.getUser().isActive())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.UNAUTHORIZED, "REFRESH_TOKEN_INVALID", "The session has ended; sign in again"));
        var refreshToken = refreshTokens.issue();
        session.renew(tokenExpiry(now, session.getRefreshExpiresAt()), refreshToken.hash());
        return response(session, refreshToken.value(), now);
    }

    /** Access token không bao giờ sống lâu hơn mốc phải đăng nhập lại của phiên. */
    private Instant tokenExpiry(Instant now, Instant deadline) {
        Instant expiresAt = now.plus(properties.tokenTtl());
        return expiresAt.isBefore(deadline) ? expiresAt : deadline;
    }

    private LoginResponse response(AuthSession session, String refreshToken, Instant now) {
        return new LoginResponse(
                tokens.issue(session, now),
                "Bearer",
                Duration.between(now, session.getExpiresAt()).toSeconds(),
                session.getExpiresAt(),
                refreshToken,
                session.getRefreshExpiresAt(),
                accounts.describe(session.getUser()));
    }

    @Transactional
    public void changePassword(UUID userId, UUID sessionId, ChangePasswordRequest request) {
        // Serialize with login, admin resets and other password changes for this account.
        UserAccount user = users.findByIdForUpdate(userId)
                .orElseThrow(() ->
                        new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required"));
        Instant now = clock.instant();
        boolean activeSession = sessions.findWithUser(sessionId)
                .filter(session -> session.getUser().getId().equals(userId) && session.isActiveAt(now))
                .isPresent();
        // Authentication may have happened before a concurrent password reset or account disable.
        if (!user.isActive() || !activeSession) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required");
        }
        if (request.currentPassword().getBytes(StandardCharsets.UTF_8).length > PasswordPolicy.MAX_UTF8_BYTES
                || !passwords.matches(request.currentPassword(), user.getPasswordHash())) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CURRENT_PASSWORD_INCORRECT", "Current password is incorrect");
        }
        user.changePassword(passwords.encode(request.newPassword()), now);
        sessions.revokeAllForUser(userId, now);
        audit.record(userId, Entity.ACCOUNT, userId, Action.CHANGE_PASSWORD, null, null, null);
    }

    /** Đọc role từ database chứ không từ JWT, để đổi role có hiệu lực ngay ở lần gọi sau. */
    @Transactional(readOnly = true)
    public PermissionsResponse permissions(UUID userId) {
        UserAccount user = users.findById(userId)
                .orElseThrow(() ->
                        new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required"));
        // Mỗi tài khoản đúng một role.
        Role role = user.getRoles().iterator().next();
        return new PermissionsResponse(
                role,
                rolePermissions.permissionsOf(role).stream()
                        .map(Permission::authority)
                        .sorted()
                        .toList());
    }

    @Transactional
    public void logout(UUID userId, UUID sessionId) {
        sessions.revoke(sessionId, userId, clock.instant());
        audit.record(userId, Entity.ACCOUNT, userId, Action.LOGOUT, null, null, null);
    }
}
