package com.fivebros.backend.ticket;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.account.UserAccountRepository;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.common.error.HiddenResourceException;
import com.fivebros.backend.security.Role;

/**
 * Quyền trên từng phiếu và từng lượt bay (AUTH-03, BR-18). Permission chỉ nói vai trò được làm loại việc gì; ở đây
 * kiểm tra người đó có được làm trên đúng phiếu này không. API mở phiếu, mở thông báo và mọi thao tác trên phiếu đều
 * phải gọi, trong cùng transaction với thao tác.
 *
 * <ul>
 *   <li>Khách chỉ thấy phiếu của mình.
 *   <li>Manager thấy mọi phiếu đã gửi, nhưng chỉ người đang được giao (currentAssigneeId) mới thao tác. Giao phiếu đi
 *       rồi thì Manager đã tiếp nhận (assignedManagerId) chỉ còn xem và trao đổi. Phiếu chưa có ai tiếp nhận thì Manager
 *       nào cũng nhận được.
 *   <li>Operator chỉ thấy phiếu có lượt bay đang giao cho mình và chỉ thao tác trên lượt bay đó.
 *   <li>Expert chỉ thấy phiếu đang hoặc đã từng giao cho mình; đang giữ phiếu thì trao đổi nội bộ và trả phiếu về
 *       Manager, không quyết định thay Manager.
 * </ul>
 *
 * <p>Không được xem thì trả 404 như phiếu không tồn tại, để không lộ mã phiếu của người khác; nhật ký
 * vẫn ghi lần bị từ chối. Được xem nhưng không
 * được thao tác thì trả 403.
 */
@Service
@Transactional(readOnly = true)
public class TicketAccessService {

    private final TicketRepository tickets;
    private final UserAccountRepository users;

    public TicketAccessService(TicketRepository tickets, UserAccountRepository users) {
        this.tickets = tickets;
        this.users = users;
    }

    /** Được mở phiếu và trao đổi trên phiếu. Manager đã giao phiếu đi vẫn qua được bước này. */
    public void requireView(UUID actorId, UUID ticketId) {
        requireView(actorId, find(ticketId));
    }

    /** Những người trong danh sách được xem phiếu này; tài khoản đã khóa hoặc đã xóa thì bỏ qua. */
    public Set<UUID> viewersAmong(Collection<UUID> people, UUID ticketId) {
        Ticket ticket = tickets.findById(ticketId).orElse(null);
        if (ticket == null) return Set.of();
        return users.findAllById(people).stream()
                .filter(UserAccount::isActive)
                .filter(user -> canView(user.getRoles().iterator().next(), user.getId(), ticket))
                .map(UserAccount::getId)
                .collect(Collectors.toSet());
    }

    /** Dùng khi service đã đọc hoặc khóa phiếu trong cùng transaction. */
    void requireView(UUID actorId, Ticket ticket) {
        if (!canView(roleOf(actorId), actorId, ticket)) {
            throw new HiddenResourceException(notFound(), "TICKET_ACCESS_DENIED");
        }
    }

    /** Được xử lý phiếu: Manager đang được giao, hoặc Manager bất kỳ khi phiếu đã gửi mà chưa ai tiếp nhận. */
    public void requireProcess(UUID actorId, UUID ticketId) {
        requireProcess(actorId, find(ticketId));
    }

    void requireProcess(UUID actorId, Ticket ticket) {
        requireView(actorId, ticket);
        boolean unclaimed = ticket.status == TicketStatus.SUBMITTED && ticket.assignedManagerId == null;
        if (roleOf(actorId) != Role.MANAGER || !unclaimed && !actorId.equals(ticket.currentAssigneeId)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "TICKET_NOT_ASSIGNED", "Only the assigned manager can process this ticket");
        }
    }

    /** Phiếu đang ở lượt Expert này, để gửi ý kiến và trả lại Manager. */
    void requireAssignedExpert(UUID actorId, Ticket ticket) {
        requireView(actorId, ticket);
        if (roleOf(actorId) != Role.EXPERT || !actorId.equals(ticket.currentAssigneeId)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "TICKET_NOT_ASSIGNED", "Only the assigned expert can return this ticket");
        }
    }

    /** Manager đã tiếp nhận phiếu, dù phiếu đang giao cho người khác. */
    void requireAcceptingManager(UUID actorId, Ticket ticket) {
        requireView(actorId, ticket);
        if (roleOf(actorId) != Role.MANAGER || !actorId.equals(ticket.assignedManagerId)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "TICKET_NOT_RESPONSIBLE",
                    "Only the manager who accepted this ticket can take it back");
        }
    }

    boolean isExpert(UUID actorId) {
        return roleOf(actorId) == Role.EXPERT;
    }

    /** Người đang giữ phiếu có phải Manager còn hoạt động không; tài khoản đã khóa thì coi như không. */
    boolean isActiveManager(UUID userId) {
        return users.findById(userId)
                .filter(user -> user.isActive() && user.getRoles().contains(Role.MANAGER))
                .isPresent();
    }

    /** Được sửa, gửi, phản hồi, hủy hoặc đóng phiếu với tư cách khách hàng sở hữu phiếu. */
    public void requireOwner(UUID actorId, UUID ticketId) {
        requireOwner(actorId, find(ticketId));
    }

    private boolean managerDraft(UUID actor, Ticket ticket) {
        return ticket.status == TicketStatus.DRAFT
                && actor.equals(ticket.createdBy)
                && "FIELD_REQUEST".equals(ticket.ticketType)
                && roleOf(actor) == Role.MANAGER;
    }

    public boolean canUploadForCustomer(UUID ticketId, String subject) {
        UUID actor = UUID.fromString(subject);
        return tickets.findById(ticketId)
                .filter(ticket -> managerDraft(actor, ticket))
                .isPresent();
    }

    void requireDraftAuthor(UUID actor, Ticket ticket) {
        if (!managerDraft(actor, ticket)) requireOwner(actor, ticket);
    }

    void requireOwner(UUID actorId, Ticket ticket) {
        requireView(actorId, ticket);
        if (roleOf(actorId) != Role.CUSTOMER || !actorId.equals(ticket.customerId)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "TICKET_NOT_OWNED", "Only the customer who owns this ticket can do this");
        }
    }

    /** Được thao tác trên lượt bay: Operator của phiên bản kế hoạch mới nhất. */
    public void requireRecordOperator(UUID actorId, UUID recordId) {
        boolean assigned =
                tickets.findAssignedOperator(recordId).filter(actorId::equals).isPresent();
        if (roleOf(actorId) != Role.OPERATOR || !assigned) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "RECORD_NOT_ASSIGNED", "Only the assigned operator can work on this record");
        }
    }

    private Ticket find(UUID ticketId) {
        return tickets.findById(ticketId).orElseThrow(TicketAccessService::notFound);
    }

    static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "TICKET_NOT_FOUND", "Ticket was not found");
    }

    private boolean canView(Role role, UUID actorId, Ticket ticket) {
        return switch (role) {
            case CUSTOMER ->
                actorId.equals(ticket.customerId) && (!neverSent(ticket) || actorId.equals(ticket.createdBy));
            // Bản nháp là của riêng người tạo cho tới khi gửi.
            case ADMIN, MANAGER -> !neverSent(ticket) || actorId.equals(ticket.createdBy);
            case OPERATOR -> tickets.hasRecordAssignedTo(ticket.id, actorId);
            case EXPERT ->
                actorId.equals(ticket.currentAssigneeId)
                        || tickets.findTicketsHandedTo(actorId).contains(ticket.id);
            case TECHNICIAN -> false;
        };
    }

    /** Bản nháp, hoặc bản nháp khách đã hủy trước khi gửi. */
    private static boolean neverSent(Ticket ticket) {
        return ticket.status == TicketStatus.DRAFT
                || ticket.status == TicketStatus.CANCELLED
                        && ticket.submittedAt == null
                        && ticket.assignedManagerId == null
                        && ticket.acceptedAt == null;
    }

    /** Đọc từ database chứ không từ JWT, để đổi role hoặc khóa tài khoản có hiệu lực ngay. */
    private Role roleOf(UUID actorId) {
        UserAccount actor = users.findById(actorId)
                .filter(UserAccount::isActive)
                .orElseThrow(() ->
                        new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required"));
        return actor.getRoles().iterator().next();
    }
}
