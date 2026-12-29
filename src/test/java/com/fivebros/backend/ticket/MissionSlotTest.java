package com.fivebros.backend.ticket;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import com.fivebros.backend.common.error.ApiException;

/** BR-27: đặt cho chính hôm nay thì ca sáng nhận trước 07:30, ca chiều trước 14:00 giờ Việt Nam. */
class MissionSlotTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 29);

    @Test
    void morningClosesAtHalfPastSeven() {
        open(MissionSlot.MORNING, TODAY, "07:29:59");
        closed(MissionSlot.MORNING, TODAY, "07:30:00");
    }

    @Test
    void afternoonClosesAtTwo() {
        open(MissionSlot.AFTERNOON, TODAY, "13:59:59");
        closed(MissionSlot.AFTERNOON, TODAY, "14:00:00");
    }

    @Test
    void otherDaysDoNotDependOnTheHour() {
        open(MissionSlot.MORNING, TODAY.plusDays(1), "23:59:59");
        closed(MissionSlot.AFTERNOON, TODAY.minusDays(1), "00:00:00");
    }

    @Test
    void aDayWithoutASlotStaysOpenUntilItsLastCutoff() {
        assertThatCode(() -> MissionSlot.requireNotPast(TODAY, at("13:59:59"))).doesNotThrowAnyException();
        assertThatThrownBy(() -> MissionSlot.requireNotPast(TODAY, at("14:00:00")))
                .isInstanceOf(ApiException.class);
    }

    private static void open(MissionSlot slot, LocalDate day, String time) {
        assertThatCode(() -> MissionSlot.requireUpcoming(slot.endsAt(day), at(time)))
                .doesNotThrowAnyException();
    }

    private static void closed(MissionSlot slot, LocalDate day, String time) {
        assertThatThrownBy(() -> MissionSlot.requireUpcoming(slot.endsAt(day), at(time)))
                .isInstanceOf(ApiException.class);
    }

    private static Instant at(String time) {
        return Instant.parse(TODAY + "T" + time + "+07:00");
    }
}
