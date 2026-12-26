package ru.booking.pricing;

import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BookingRulesTest {
    private final ZoneId zone = ZoneId.of("Europe/Moscow");
    private final ZonedDateTime now = ZonedDateTime.of(2026, 12, 26, 9, 0, 0, 0, zone);

    @Test
    void allowsBookingExactlyInsideWeeklyInterval() {
        ZonedDateTime start = ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, zone); // Monday
        assertDoesNotThrow(() -> BookingRules.validate(start, start.plusHours(1), now, zone,
                30, 60, List.of(new ScheduleInterval(1, 600, 660))));
    }

    @Test
    void rejectsPastMisalignedAndClosedBookings() {
        ZonedDateTime start = ZonedDateTime.of(2026, 12, 28, 10, 15, 0, 0, zone);
        assertThrows(IllegalArgumentException.class, () -> BookingRules.validate(start, start.plusHours(1), now,
                zone, 30, 30, List.of(new ScheduleInterval(1, 600, 660))));

        ZonedDateTime past = now.minusMinutes(30);
        assertThrows(IllegalArgumentException.class, () -> BookingRules.validate(past, past.plusMinutes(30), now,
                zone, 30, 30, List.of(new ScheduleInterval(5, 0, 1440))));

        ZonedDateTime closedDay = ZonedDateTime.of(2026, 12, 29, 10, 0, 0, 0, zone);
        assertThrows(IllegalArgumentException.class, () -> BookingRules.validate(closedDay, closedDay.plusMinutes(30), now,
                zone, 30, 30, List.of(new ScheduleInterval(1, 0, 1440))));
    }

    @Test
    void checksNextWeekdayWhenBookingCrossesMidnight() {
        ZonedDateTime start = ZonedDateTime.of(2026, 12, 28, 23, 30, 0, 0, zone);
        assertDoesNotThrow(() -> BookingRules.validate(start, start.plusHours(1), now, zone,
                30, 60, List.of(new ScheduleInterval(1, 1410, 1440), new ScheduleInterval(2, 0, 30))));
        assertThrows(IllegalArgumentException.class, () -> BookingRules.validate(start, start.plusHours(1), now, zone,
                30, 60, List.of(new ScheduleInterval(1, 1410, 1440))));
    }

    @Test
    void acceptsSixHourBookingFromNinePmUntilThreeAmWhenBothDaysAreOpen() {
        ZonedDateTime start = ZonedDateTime.of(2026, 12, 28, 21, 0, 0, 0, zone);
        assertDoesNotThrow(() -> BookingRules.validate(start, start.plusHours(6), now, zone,
                60, 60, List.of(new ScheduleInterval(1, 1260, 1440), new ScheduleInterval(2, 0, 180))));
        assertThrows(IllegalArgumentException.class, () -> BookingRules.validate(start, start.plusHours(6), now, zone,
                60, 60, List.of(new ScheduleInterval(1, 1260, 1440))));
    }

    @Test
    void acceptsTwoDayBookingWhenEveryDayIsOpenAroundTheClock() {
        ZonedDateTime start = ZonedDateTime.of(2026, 12, 28, 0, 0, 0, 0, zone);
        List<ScheduleInterval> alwaysOpen = java.util.stream.IntStream.rangeClosed(1, 7)
                .mapToObj(day -> new ScheduleInterval(day, 0, 1440)).toList();
        assertDoesNotThrow(() -> BookingRules.validate(start, start.plusHours(48), now, zone,
                60, 60, alwaysOpen));
    }
}
