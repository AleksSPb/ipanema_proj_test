package ru.booking.pricing;

import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

/** Shared validation for administrator and public bookings. Intervals use [start, end). */
public final class BookingRules {
    private BookingRules() {}

    public static void validate(ZonedDateTime startsAt, ZonedDateTime endsAt, ZonedDateTime now,
                                ZoneId businessZone, int slotMinutes, int minDurationMinutes,
                                List<ScheduleInterval> schedule) {
        if (startsAt == null || endsAt == null || now == null) throw new IllegalArgumentException("Booking times are required");
        if (businessZone == null) throw new IllegalArgumentException("Business timezone is required");
        if (slotMinutes <= 0 || minDurationMinutes <= 0) throw new IllegalArgumentException("Room duration settings must be positive");
        if (!startsAt.isBefore(endsAt)) throw new IllegalArgumentException("Booking end must be after start");
        if (startsAt.isBefore(now)) throw new IllegalArgumentException("Booking cannot start in the past");
        long duration = Duration.between(startsAt.toInstant(), endsAt.toInstant()).toMinutes();
        if (Duration.between(startsAt.toInstant(), endsAt.toInstant()).getSeconds() % 60 != 0
                || duration < minDurationMinutes || duration % slotMinutes != 0) {
            throw new IllegalArgumentException("Booking must align to slotMinutes and meet minDurationMinutes");
        }
        ZonedDateTime businessStart = startsAt.withZoneSameInstant(businessZone);
        if (businessStart.getSecond() != 0 || businessStart.getNano() != 0
                || (businessStart.getHour() * 60 + businessStart.getMinute()) % slotMinutes != 0) {
            throw new IllegalArgumentException("Booking start must align to slotMinutes in the business timezone");
        }
        if (schedule == null || schedule.isEmpty()) throw new IllegalArgumentException("Room is closed on this date");

        // Check each slot in the business timezone, so a booking crossing midnight uses both weekdays.
        ZonedDateTime cursor = startsAt.withZoneSameInstant(businessZone);
        ZonedDateTime businessEnd = endsAt.withZoneSameInstant(businessZone);
        while (cursor.toInstant().isBefore(businessEnd.toInstant())) {
            ZonedDateTime next = cursor.plusMinutes(slotMinutes);
            if (next.toInstant().isAfter(businessEnd.toInstant())) next = businessEnd;
            int weekday = cursor.getDayOfWeek().getValue();
            int openMinute = cursor.getHour() * 60 + cursor.getMinute();
            int closeMinute = next.toLocalDate().equals(cursor.toLocalDate())
                    ? next.getHour() * 60 + next.getMinute() : 1440;
            boolean covered = schedule.stream().anyMatch(i -> i.dayOfWeek() == weekday
                    && i.openMinute() <= openMinute && i.closeMinute() >= closeMinute);
            if (!covered) throw new IllegalArgumentException("Booking includes time outside the room schedule");
            cursor = next;
        }
    }
}
