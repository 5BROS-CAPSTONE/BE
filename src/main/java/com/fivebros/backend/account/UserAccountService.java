package com.fivebros.backend.account;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.account.dto.ActivationLinkResponse;
import com.fivebros.backend.account.dto.CreateUserRequest;
import com.fivebros.backend.account.dto.CustomerProfileRequest;
import com.fivebros.backend.account.dto.UpdateCustomerProfileRequest;
import com.fivebros.backend.account.dto.UpdateUserRequest;
import com.fivebros.backend.account.dto.UserResponse;
import com.fivebros.backend.audit.AuditCodes.Action;
import com.fivebros.backend.audit.AuditCodes.Entity;
import com.fivebros.backend.audit.AuditService;
import com.fivebros.backend.auth.AuthSessionRepository;
import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.settings.SystemSettingsService;

@Service
@Transactional(readOnly = true)
public class UserAccountService {

    private static final SecureRandom RANDOM = new SecureRandom();

    /** Các trường tài khoản được chụp vào nhật ký. Không có mật khẩu hay hash. */
    private static final String[] AUDITED_FIELDS = {"email", "fullName", "roles", "status", "customerProfile"};

    private final UserAccountRepository users;
    private final CustomerProfileRepository profiles;
    private final AccountActivationTokenRepository activationTokens;
    private final AuthSessionRepository sessions;
    private final PasswordEncoder passwords;
    private final AuditService audit;
    private final SystemSettingsService settings;
    private final Clock clock;

    public UserAccountService(
            UserAccountRepository users,
            CustomerProfileRepository profiles,
            AccountActivationTokenRepository activationTokens,
            AuthSessionRepository sessions,
            PasswordEncoder passwords,
            AuditService audit,
            SystemSettingsService settings,
            Clock clock) {
        this.users = users;
        this.profiles = profiles;
        this.activationTokens = activationTokens;
        this.sessions = sessions;
        this.passwords = passwords;
        this.audit = audit;
        this.settings = settings;
        this.clock = clock;
    }

    public PageResponse<UserResponse> list(String search, AccountStatus status, Role role, int page, int size) {
        Sort sort = Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by("id"));
        var accounts =
                users.search(search.strip().toLowerCase(Locale.ROOT), status, role, PageRequest.of(page, size, sort));
        List<UUID> ids = accounts.map(UserAccount::getId).getContent();
        Map<UUID, CustomerProfile> customerProfiles = profilesOf(ids);
        Set<UUID> activated = customerProfiles.isEmpty()
                ? Set.of()
                : new HashSet<>(activationTokens.findActivatedUserIds(customerProfiles.keySet()));
        return PageResponse.from(accounts.map(user ->
                UserResponse.from(user, customerProfiles.get(user.getId()), !activated.contains(user.getId()))));
    }

    public UserResponse get(UUID id) {
        return describe(findUser(id));
    }

    /** Thông tin tài khoản kèm hồ sơ khách hàng nếu có; dùng chung cho /users, /auth/me và đăng nhập. */
    public UserResponse describe(UserAccount user) {
        CustomerProfile profile = profiles.findById(user.getId()).orElse(null);
        return UserResponse.from(user, profile, profile != null && !activated(user.getId()));
    }

    private boolean activated(UUID userId) {
        return !activationTokens.findActivatedUserIds(List.of(userId)).isEmpty();
    }

    @Transactional
    public UserResponse create(CreateUserRequest request) {
        String email = EmailAddress.normalize(request.email());
        if (users.existsByEmail(email)) {
            throw emailAlreadyExists();
        }
        boolean customer = request.roles().contains(Role.CUSTOMER);
        if (!customer && request.customerProfile() != null) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "CUSTOMER_PROFILE_NOT_ALLOWED",
                    "Only CUSTOMER accounts have a customer profile");
        }
        if (customer && request.password() != null) {
            // Admin không biết mật khẩu của khách: khách tự đặt qua link kích hoạt.
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "CUSTOMER_PASSWORD_NOT_ALLOWED",
                    "Customers set their own password through an activation link");
        }
        if (!customer && request.password() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PASSWORD_REQUIRED", "Staff accounts need a password");
        }
        String fullName = request.fullName().strip();
        // Khách nhận một mật khẩu ngẫu nhiên không ai biết, nên chưa đăng nhập được cho tới khi kích hoạt.
        String password = customer ? randomSecret() : request.password();
        UserAccount user = users.saveAndFlush(
                new UserAccount(email, fullName, passwords.encode(password), request.roles(), clock.instant()));
        if (!customer) {
            return created(UserResponse.from(user, null, false));
        }
        CustomerProfileRequest details = request.customerProfile();
        String displayName = details == null ? null : blankToNull(details.displayName());
        CustomerProfile profile = profiles.saveAndFlush(new CustomerProfile(
                user.getId(),
                displayName == null ? fullName : displayName,
                details == null ? null : blankToNull(details.phone()),
                clock.instant()));
        return created(UserResponse.from(user, profile, true));
    }

    private UserResponse created(UserResponse response) {
        audit.record(Entity.ACCOUNT, response.id(), Action.CREATE, null, snapshot(response));
        return response;
    }

    private Object snapshot(UserResponse response) {
        return audit.pick(response, AUDITED_FIELDS);
    }

    /**
     * Cấp link kích hoạt mới cho khách hàng, thay link cũ chưa dùng. Dùng cả cho lần đầu và khi khách quên mật khẩu;
     * mật khẩu hiện tại vẫn dùng được cho tới khi khách đặt mật khẩu mới qua link.
     */
    @Transactional
    public ActivationLinkResponse issueActivationLink(UUID actorId, UUID id) {
        UserAccount user = users.findByIdForUpdate(id).orElseThrow(this::userNotFound);
        if (!profiles.existsById(id)) {
            throw notACustomer();
        }
        if (!user.isActive()) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "ACCOUNT_DISABLED", "Unlock the account before sending an activation link");
        }
        activationTokens.deleteOpenForUser(id);
        String token = randomSecret();
        Instant now = clock.instant();
        AccountActivationToken saved = activationTokens.saveAndFlush(new AccountActivationToken(
                id, hash(token), actorId, now, now.plus(settings.current().activationLinkTtl())));
        audit.record(
                actorId,
                Entity.ACCOUNT,
                id,
                Action.ISSUE_ACTIVATION_LINK,
                null,
                Map.of("expiresAt", saved.getExpiresAt().toString()),
                null);
        return new ActivationLinkResponse(token, saved.getExpiresAt());
    }

    /** Khách mở link và tự đặt mật khẩu. Link chỉ dùng một lần; mọi phiên cũ bị thu hồi. */
    @Transactional
    public void activate(String token, String password) {
        AccountActivationToken activation = activationTokens
                .findByTokenHashForUpdate(hash(token))
                .filter(found -> !found.isUsed())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "ACTIVATION_TOKEN_INVALID",
                        "The activation link is invalid or has already been used"));
        Instant now = clock.instant();
        if (activation.isExpired(now)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "ACTIVATION_TOKEN_EXPIRED", "The activation link has expired");
        }
        UserAccount user = users.findByIdForUpdate(activation.getUserId()).orElseThrow(this::userNotFound);
        if (!user.isActive()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_DISABLED", "The account is disabled");
        }
        user.changePassword(passwords.encode(password), now);
        activation.markUsed(now);
        sessions.revokeAllForUser(user.getId(), now);
        users.flush();
        // Khách chưa đăng nhập khi mở link, nên người thực hiện là chính tài khoản được kích hoạt.
        audit.record(user.getId(), Entity.ACCOUNT, user.getId(), Action.ACTIVATE, null, null, null);
    }

    @Transactional
    public UserResponse updateCustomerProfile(UUID id, UpdateCustomerProfileRequest request) {
        UserAccount user = users.findByIdForUpdate(id).orElseThrow(this::userNotFound);
        CustomerProfile profile = profiles.findById(id).orElseThrow(this::notACustomer);
        Object before = audit.pick(describe(user), "customerProfile");
        profile.update(request.displayName().strip(), blankToNull(request.phone()));
        user.touch(clock.instant());
        users.flush();
        UserResponse after = describe(user);
        audit.record(Entity.CUSTOMER_PROFILE, id, Action.UPDATE, before, audit.pick(after, "customerProfile"));
        return after;
    }

    /** Người đang đăng nhập tự sửa hồ sơ của mình (AUTH-06). Email, vai trò và trạng thái chỉ Admin đổi. */
    @Transactional
    public UserResponse updateOwnProfile(UUID id, String fullName, UpdateCustomerProfileRequest customerProfile) {
        UserAccount user = users.findByIdForUpdate(id).orElseThrow(this::userNotFound);
        Object before = snapshot(describe(user));
        if (customerProfile != null) {
            CustomerProfile profile = profiles.findById(id)
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.BAD_REQUEST,
                            "CUSTOMER_PROFILE_NOT_ALLOWED",
                            "Only CUSTOMER accounts have a customer profile"));
            profile.update(customerProfile.displayName().strip(), blankToNull(customerProfile.phone()));
        }
        user.updateProfile(user.getEmail(), fullName.strip(), clock.instant());
        users.flush();
        UserResponse after = describe(user);
        audit.record(id, Entity.ACCOUNT, id, Action.UPDATE, before, snapshot(after), null);
        return after;
    }

    @Transactional
    public UserResponse update(UUID actorId, UUID id, UpdateUserRequest request) {
        // Status and role changes share the same lock order to protect the last active admin.
        users.lockUsersWithRole(Role.ADMIN);
        requireAdministrator(actorId);
        UserAccount user = users.findByIdForUpdate(id).orElseThrow(this::userNotFound);
        Object before = snapshot(describe(user));
        AccountStatus previousStatus = user.getStatus();
        String email = EmailAddress.normalize(request.email());
        if (users.existsByEmailAndIdNot(email, id)) {
            throw emailAlreadyExists();
        }
        user.updateProfile(email, request.fullName().strip(), clock.instant());
        if (request.status() != null && request.status() != user.getStatus()) {
            if (request.status() == AccountStatus.DISABLED
                    && user.getRoles().contains(Role.ADMIN)
                    && users.countActiveUsersWithRole(Role.ADMIN) <= 1) {
                throw lastAdministratorRequired();
            }
            if (request.status() == AccountStatus.DISABLED && actorId.equals(id)) {
                throw new ApiException(
                        HttpStatus.CONFLICT, "SELF_LOCK_NOT_ALLOWED", "Administrators cannot lock their own account");
            }
            if (request.status() == AccountStatus.ACTIVE && user.getRoles().isEmpty()) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "ACCOUNT_ROLES_REQUIRED",
                        "Assign at least one role before activating the account");
            }
            user.changeStatus(request.status(), clock.instant());
            if (!user.isActive()) {
                sessions.revokeAllForUser(id, clock.instant());
            }
        }
        users.flush();
        UserResponse after = describe(user);
        String action =
                previousStatus == user.getStatus() ? Action.UPDATE : user.isActive() ? Action.UNLOCK : Action.LOCK;
        String reason = previousStatus == user.getStatus() ? null : blankToNull(request.reason());
        audit.record(actorId, Entity.ACCOUNT, id, action, before, snapshot(after), reason);
        return after;
    }

    @Transactional
    public UserResponse resetPassword(UUID id, String password) {
        UserAccount user = users.findByIdForUpdate(id).orElseThrow(this::userNotFound);
        if (profiles.existsById(id)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "CUSTOMER_PASSWORD_BY_LINK",
                    "Customers reset their own password through an activation link");
        }
        user.changePassword(passwords.encode(password), clock.instant());
        sessions.revokeAllForUser(id, clock.instant());
        users.flush();
        audit.record(Entity.ACCOUNT, id, Action.RESET_PASSWORD, null, null);
        return describe(user);
    }

    @Transactional
    public UserResponse assignRoles(UUID actorId, UUID userId, Set<Role> roles) {
        // Serialize role changes through the current admins to protect the last admin.
        users.lockUsersWithRole(Role.ADMIN);
        requireAdministrator(actorId);
        UserAccount user = users.findByIdForUpdate(userId).orElseThrow(this::userNotFound);
        if (user.isActive()
                && user.getRoles().contains(Role.ADMIN)
                && !roles.contains(Role.ADMIN)
                && users.countActiveUsersWithRole(Role.ADMIN) <= 1) {
            throw lastAdministratorRequired();
        }
        if (user.getRoles().contains(Role.CUSTOMER) != roles.contains(Role.CUSTOMER)) {
            // Phiếu, trang trại và thông báo của khách trỏ vào customer_profiles, nên không đổi qua lại
            // giữa khách và nhân viên; cần vai trò khác thì tạo tài khoản mới.
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "CUSTOMER_ROLE_LOCKED",
                    "Customer and staff roles cannot be swapped; create a new account instead");
        }
        Object before = Map.of("roles", user.getRoles().stream().sorted().toList());
        user.replaceRoles(roles, clock.instant());
        users.flush();
        audit.record(
                actorId,
                Entity.ACCOUNT,
                userId,
                Action.ASSIGN_ROLES,
                before,
                Map.of("roles", user.getRoles().stream().sorted().toList()),
                null);
        return describe(user);
    }

    private Map<UUID, CustomerProfile> profilesOf(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return profiles.findAllById(ids).stream()
                .collect(Collectors.toMap(CustomerProfile::getUserId, Function.identity()));
    }

    private static String randomSecret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private UserAccount findUser(UUID id) {
        return users.findById(id).orElseThrow(this::userNotFound);
    }

    private void requireAdministrator(UUID actorId) {
        UserAccount actor = findUser(actorId);
        if (!actor.isActive() || !actor.getRoles().contains(Role.ADMIN)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Administrator role is required");
        }
    }

    private ApiException lastAdministratorRequired() {
        return new ApiException(
                HttpStatus.CONFLICT, "LAST_ADMIN_REQUIRED", "The system must retain at least one active administrator");
    }

    private ApiException notACustomer() {
        return new ApiException(HttpStatus.CONFLICT, "NOT_A_CUSTOMER", "The account does not have a customer profile");
    }

    private ApiException userNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User account was not found");
    }

    private ApiException emailAlreadyExists() {
        return new ApiException(HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS", "Email is already in use");
    }
}
