package com.fivebros.backend.live;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.fivebros.backend.audit.TicketActivity;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.ticket.TicketAccessService;

/**
 * Giữ các trang web đang mở và báo cho đúng người khi phiếu họ được xem có thay đổi. Tin gửi đi không kèm nội dung:
 * trang nhận tin rồi tự tải lại qua API thường, nên quyền xem vẫn do API đó kiểm tra.
 *
 * <p>Danh sách nằm trong bộ nhớ của một máy chủ. Chạy nhiều máy chủ cùng lúc thì cần kênh chung giữa các máy.
 */
@Component
public class LiveUpdates {

    static final int MAX_STREAMS_PER_USER = 20;
    /** Có tin đều đặn thì máy chủ trung gian không đóng đường nối vì tưởng đã bỏ không. */
    private static final Duration HEARTBEAT = Duration.ofSeconds(25);

    private static final Logger log = LoggerFactory.getLogger(LiveUpdates.class);

    private final Map<UUID, List<SseEmitter>> streams = new ConcurrentHashMap<>();
    private final TicketAccessService access;
    /** Gửi ở luồng riêng để người vừa thao tác không phải chờ mạng của người khác. */
    private final ScheduledExecutorService sender = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("live-updates").daemon().factory());

    public LiveUpdates(TicketAccessService access) {
        this.access = access;
        sender.scheduleWithFixedDelay(this::heartbeat, HEARTBEAT.toSeconds(), HEARTBEAT.toSeconds(), TimeUnit.SECONDS);
    }

    public SseEmitter open(UUID userId, Duration lifetime) {
        SseEmitter stream = new SseEmitter(Math.max(1, lifetime.toMillis()));
        streams.compute(userId, (id, current) -> {
            List<SseEmitter> mine = current == null ? new CopyOnWriteArrayList<>() : current;
            if (mine.size() >= MAX_STREAMS_PER_USER) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_STREAMS", "Too many open streams");
            }
            mine.add(stream);
            return mine;
        });
        stream.onCompletion(() -> forget(userId, stream));
        stream.onError(error -> forget(userId, stream));
        stream.onTimeout(stream::complete);
        send(userId, stream, SseEmitter.event().name("ready").data("ok"));
        return stream;
    }

    @TransactionalEventListener
    void ticketChanged(TicketActivity activity) {
        if (streams.isEmpty() || sender.isShutdown()) return;
        sender.execute(() -> {
            try {
                Set<UUID> viewers = access.viewersAmong(streams.keySet(), activity.ticketId());
                for (UUID viewer : viewers) {
                    for (SseEmitter stream : streams.getOrDefault(viewer, List.of())) {
                        send(viewer, stream, SseEmitter.event().name("tickets").data("changed"));
                    }
                }
            } catch (RuntimeException e) {
                // Mất một tin thì trang vẫn đúng ở lần tải sau; không được làm chết luồng gửi.
                log.warn("Could not announce a ticket change", e);
            }
        });
    }

    private void heartbeat() {
        streams.forEach((userId, mine) ->
                mine.forEach(stream -> send(userId, stream, SseEmitter.event().comment("ping"))));
    }

    private void send(UUID userId, SseEmitter stream, SseEmitter.SseEventBuilder event) {
        try {
            stream.send(event);
        } catch (IOException | IllegalStateException e) {
            // Người dùng đã đóng trang.
            forget(userId, stream);
        }
    }

    private void forget(UUID userId, SseEmitter stream) {
        streams.computeIfPresent(userId, (id, mine) -> {
            mine.remove(stream);
            return mine.isEmpty() ? null : mine;
        });
    }

    int openStreams(UUID userId) {
        return streams.getOrDefault(userId, List.of()).size();
    }

    /** Đóng hết khi tắt máy chủ, nếu không lần tắt phải chờ các đường nối này tự hết hạn. */
    @EventListener(ContextClosedEvent.class)
    void close() {
        sender.shutdownNow();
        streams.values().forEach(mine -> mine.forEach(SseEmitter::complete));
        streams.clear();
    }
}
