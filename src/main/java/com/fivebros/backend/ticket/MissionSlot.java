package com.fivebros.backend.ticket;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

import org.springframework.http.HttpStatus;

import com.fivebros.backend.common.error.ApiException;

/** Khách chọn một ngày chưa qua và đúng một khung giờ theo giờ Việt Nam. */
public enum MissionSlot {
    MORNING(LocalTime.of(6, 0), LocalTime.of(11, 0)),
    AFTERNOON(LocalTime.of(13, 0), LocalTime.of(18, 0));

    static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final LocalTime from;
    private final LocalTime to;

    MissionSlot(LocalTime from, LocalTime to) {
        this.from = from;
        this.to = to;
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

    static void requireNotPast(LocalDate day, Instant now) {
        if (day.isBefore(now.atZone(ZONE).toLocalDate())) throw past();
    }

    /** Đặt trong hôm nay vẫn được, miễn là khung giờ đó chưa kết thúc. */
    static void requireUpcoming(Instant end, Instant now) {
        if (!end.isAfter(now)) throw past();
    }

    private static ApiException past() {
        return new ApiException(
                HttpStatus.BAD_REQUEST, "MISSION_DATE_IN_PAST", "Choose a day and time slot that have not passed");
    }
}
