package com.fivebros.backend.ticket;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

import org.springframework.http.HttpStatus;

import com.fivebros.backend.common.error.ApiException;

/** BR-27: khách chọn một ngày, sớm nhất hôm nay + 2, và đúng một khung giờ theo giờ Việt Nam. */
enum MissionSlot {
    MORNING(LocalTime.of(6, 0), LocalTime.of(11, 0)),
    AFTERNOON(LocalTime.of(13, 0), LocalTime.of(18, 0));

    static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    static final int DAYS_AHEAD = 2;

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

    static void requireBookable(Instant start, Instant now) {
        LocalDate earliest = now.atZone(ZONE).toLocalDate().plusDays(DAYS_AHEAD);
        if (start.atZone(ZONE).toLocalDate().isBefore(earliest)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "MISSION_DATE_TOO_SOON",
                    "Book at least " + DAYS_AHEAD + " days ahead; the earliest day is " + earliest);
        }
    }
}
