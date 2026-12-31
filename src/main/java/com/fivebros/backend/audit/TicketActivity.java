package com.fivebros.backend.audit;

import java.util.UUID;

/** Một phiếu vừa có thay đổi. Phát trong transaction của thao tác; người nghe chỉ xử lý sau khi commit. */
public record TicketActivity(UUID ticketId) {}
