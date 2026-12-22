package com.fivebros.backend.audit;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Subquery;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.account.UserAccountRepository;
import com.fivebros.backend.audit.dto.AuditEventResponse;
import com.fivebros.backend.audit.dto.AuditQuery;
import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.common.error.ApiException;

/**
 * Ghi và đọc nhật ký thao tác (AUTH-05). Service nghiệp vụ gọi {@link #record} trong chính transaction của
 * thao tác, nên thao tác lỗi thì dòng nhật ký cũng không còn. Riêng việc bị từ chối (đăng nhập sai) dùng
 * {@link #recordIndependently} để vẫn được ghi khi transaction gốc rollback.
 *
 * <p>Không bao giờ đưa mật khẩu, hash hay token vào before/after: chỉ chụp các trường được chọn bằng {@link #pick}.
 */
@Service
@Transactional(readOnly = true)
public class AuditService {

    private final AuditEventRepository events;
    private final UserAccountRepository users;
    private final ObjectMapper json;
    private final Clock clock;

    public AuditService(AuditEventRepository events, UserAccountRepository users, ObjectMapper json, Clock clock) {
        this.events = events;
        this.users = users;
        this.json = json;
        this.clock = clock;
    }

    /** Ghi một thao tác, người thực hiện lấy từ phiên đăng nhập hiện tại. */
    @Transactional
    public void record(String entityType, Object entityKey, String action, Object before, Object after) {
        record(currentActor().orElse(null), entityType, entityKey, action, before, after, null);
    }

    @Transactional
    public void record(
            UUID actorId,
            String entityType,
            Object entityKey,
            String action,
            Object before,
            Object after,
            String reason) {
        events.save(new AuditEvent(
                actorId,
                entityType,
                String.valueOf(entityKey),
                action,
                toJson(before),
                toJson(after),
                reason,
                clock.instant()));
    }

    /** Ghi trong transaction riêng, giữ lại dòng nhật ký kể cả khi thao tác gốc bị từ chối và rollback. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordIndependently(
            UUID actorId, String entityType, Object entityKey, String action, Object after, String reason) {
        record(actorId, entityType, entityKey, action, null, after, reason);
    }

    /** Chụp một số trường của DTO để làm before/after. Trường không có thì bỏ qua. */
    public ObjectNode pick(Object source, String... fields) {
        JsonNode tree = json.valueToTree(source);
        ObjectNode result = json.createObjectNode();
        for (String field : fields) {
            JsonNode value = tree.get(field);
            if (value != null) {
                result.set(field, value);
            }
        }
        return result;
    }

    public PageResponse<AuditEventResponse> search(AuditQuery query, int page, int size) {
        if (query.from() != null && query.to() != null && query.from().isAfter(query.to())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TIME_RANGE", "from must not be after to");
        }
        Sort sort = Sort.by(Sort.Direction.DESC, "occurredAt").and(Sort.by(Sort.Direction.DESC, "id"));
        var found = events.findAll(filter(query), PageRequest.of(page, size, sort));
        List<UUID> actorIds = found.getContent().stream()
                .map(AuditEvent::getActorId)
                .filter(id -> id != null)
                .distinct()
                .toList();
        Map<UUID, UserAccount> actors = actorIds.isEmpty()
                ? Map.of()
                : users.findAllById(actorIds).stream()
                        .collect(Collectors.toMap(UserAccount::getId, Function.identity()));
        return PageResponse.from(found.map(event -> AuditEventResponse.from(
                event,
                event.getActorId() == null ? null : actors.get(event.getActorId()),
                fromJson(event.getBefore()),
                fromJson(event.getAfter()))));
    }

    private static Specification<AuditEvent> filter(AuditQuery query) {
        return (root, criteria, cb) -> {
            List<Predicate> where = new ArrayList<>();
            if (query.actorId() != null) where.add(cb.equal(root.get("actorId"), query.actorId()));
            if (query.entityType() != null) where.add(cb.equal(root.get("entityType"), query.entityType()));
            if (query.entityKey() != null) where.add(cb.equal(root.get("entityKey"), query.entityKey()));
            if (query.actionCode() != null) where.add(cb.equal(root.get("actionCode"), query.actionCode()));
            if (query.from() != null) where.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), query.from()));
            if (query.to() != null) where.add(cb.lessThanOrEqualTo(root.get("occurredAt"), query.to()));
            if (query.involving() != null) {
                // Lịch sử của một tài khoản: việc người đó làm và việc người khác làm trên tài khoản đó.
                where.add(cb.or(
                        cb.equal(root.get("actorId"), query.involving()),
                        cb.equal(root.get("entityKey"), query.involving().toString())));
            }
            String term = query.search() == null ? "" : query.search().strip().toLowerCase(Locale.ROOT);
            if (!term.isEmpty()) {
                String pattern =
                        "%" + term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                Subquery<UUID> actor = criteria.subquery(UUID.class);
                var account = actor.from(UserAccount.class);
                actor.select(account.get("id"))
                        .where(cb.or(
                                cb.like(cb.lower(account.get("email")), pattern, '\\'),
                                cb.like(cb.lower(account.get("fullName")), pattern, '\\')));
                where.add(cb.or(
                        cb.like(cb.lower(root.get("entityKey")), pattern, '\\'),
                        cb.like(cb.lower(cb.coalesce(root.get("reason"), "")), pattern, '\\'),
                        root.get("actorId").in(actor)));
            }
            return cb.and(where.toArray(Predicate[]::new));
        };
    }

    /** Người đang đăng nhập, lấy từ subject của JWT. Không có phiên (đăng nhập, kích hoạt) thì rỗng. */
    public static Optional<UUID> currentActor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            try {
                return Optional.of(UUID.fromString(jwt.getSubject()));
            } catch (IllegalArgumentException ignored) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private String toJson(Object value) {
        if (value == null) return null;
        return json.writeValueAsString(value);
    }

    private JsonNode fromJson(String value) {
        return value == null ? null : json.readTree(value);
    }
}
