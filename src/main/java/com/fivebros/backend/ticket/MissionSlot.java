package com.fivebros.backend.ticket;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

import org.springframework.http.HttpStatus;

import com.fivebros.backend.common.error.ApiException;

/** Khách chọn một ngày chưa qua và đúng một khung giờ theo giờ Việt Nam. */
public enum MissionSlot {
    MORNING(LocalTime.of(6, 0), LocalTime.of(11, 0), LocalTime.of(7, 30)),
    AFTERNOON(LocalTime.of(13, 0), LocalTime.of(18, 0), LocalTime.of(14, 0));

    static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final LocalTime from;
    private final LocalTime to;
    /** Giờ chót nhận đặt cho chính hôm đó (BR-27): từ đúng giờ này thì không nhận nữa. */
    private final LocalTime cutoff;

    MissionSlot(LocalTime from, LocalTime to, LocalTime cutoff) {
        this.from = from;
        this.to = to;
        this.cutoff = cutoff;
    }

    Instant startsAt(LocalDate day) {
        return day.atTime(from).atZone(ZONE).toInstant();
    }

    Instant endsAt(LocalDate day) {
        return day.atTime(to).atZone(ZONE).toInstant();
    }

    static void requireSlot(Instant start, Instant end) {
        LocalDate day = start.atZone(ZONE).toLocalDate();
        for (MissionSlot slot : values()) {
            if (slot.startsAt(day).equals(start) && slot.endsAt(day).equals(end)) return;
        }
        throw new ApiException(
                HttpStatus.BAD_REQUEST, "INVALID_TIME_SLOT", "Choose one day and either 06:00-11:00 or 13:00-18:00");
    }

    /** Ngày chưa qua và còn ít nhất một khung giờ nhận đặt. */
    static void requireNotPast(LocalDate day, Instant now) {
        requireUpcoming(AFTERNOON.endsAt(day), now);
    }

    /** Đặt trong hôm nay vẫn được, miễn là chưa tới giờ chót nhận đặt của khung giờ đó. */
    static void requireUpcoming(Instant end, Instant now) {
        LocalDate day = end.atZone(ZONE).toLocalDate();
        Instant closes = end;
        for (MissionSlot slot : values()) {
            if (slot.endsAt(day).equals(end))
                closes = day.atTime(slot.cutoff).atZone(ZONE).toInstant();
        }
        if (!now.isBefore(closes)) throw past();
    }

    private static ApiException past() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "MISSION_DATE_IN_PAST",
                "Choose a day and time slot that are still open for booking");
    }
}
