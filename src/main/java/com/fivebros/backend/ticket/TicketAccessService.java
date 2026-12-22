package com.fivebros.backend.ticket;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.account.UserAccountRepository;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.security.Role;

/**
 * Quyền trên từng phiếu và từng lượt bay (AUTH-03, BR-18). Permission chỉ nói vai trò được làm loại việc gì; ở đây
 * kiểm tra người đó có được làm trên đúng phiếu này không. API mở phiếu, mở thông báo và mọi thao tác trên phiếu đều
 * phải gọi, trong cùng transaction với thao tác.
 *
 * <ul>
 *   <li>Khách chỉ thấy phiếu của mình.
 *   <li>Manager thấy mọi phiếu đã gửi, nhưng chỉ người đang được giao mới thao tác; phiếu chưa giao cho ai thì Manager
 *       nào cũng nhận được.
 *   <li>Operator chỉ thấy phiếu có lượt bay đang giao cho mình và chỉ thao tác trên lượt bay đó.
 * </ul>
 *
 * <p>Không được xem thì trả 404 như phiếu không tồn tại, để không lộ mã phiếu của người khác. Được xem nhưng không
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
        visibleTicket(actorId, ticketId);
    }

    /** Được xử lý phiếu: Manager đang được giao, hoặc Manager bất kỳ khi phiếu chưa giao cho ai. */
    public void requireProcess(UUID actorId, UUID ticketId) {
        Ticket ticket = visibleTicket(actorId, ticketId);
        boolean mine = ticket.assignedManagerId == null || ticket.assignedManagerId.equals(actorId);
        if (ticket.status == TicketStatus.DRAFT || roleOf(actorId) != Role.MANAGER || !mine) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "TICKET_NOT_ASSIGNED", "Only the assigned manager can process this ticket");
        }
    }

    /** Được sửa, gửi, phản hồi, hủy hoặc đóng phiếu với tư cách khách hàng sở hữu phiếu. */
    public void requireOwner(UUID actorId, UUID ticketId) {
        Ticket ticket = visibleTicket(actorId, ticketId);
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

    private Ticket visibleTicket(UUID actorId, UUID ticketId) {
        Role role = roleOf(actorId);
        return tickets.findById(ticketId)
                .filter(ticket -> canView(role, actorId, ticket))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "TICKET_NOT_FOUND", "Ticket was not found"));
    }

    private boolean canView(Role role, UUID actorId, Ticket ticket) {
        return switch (role) {
            case CUSTOMER -> actorId.equals(ticket.customerId);
            // Bản nháp là của riêng người tạo cho tới khi gửi.
            case ADMIN, MANAGER -> ticket.status != TicketStatus.DRAFT || actorId.equals(ticket.createdBy);
            case OPERATOR -> tickets.hasRecordAssignedTo(ticket.id, actorId);
            case EXPERT, TECHNICIAN -> false;
        };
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
