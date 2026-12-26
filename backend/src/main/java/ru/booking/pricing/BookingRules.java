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
        if (startsAt.isBefore(now)) throw new IllegalArgumentException("Выбранное время уже прошло.");
        long duration = Duration.between(startsAt.toInstant(), endsAt.toInstant()).toMinutes();
        if (Duration.between(startsAt.toInstant(), endsAt.toInstant()).getSeconds() % 60 != 0
                || duration < minDurationMinutes || duration % slotMinutes != 0) {
            throw new IllegalArgumentException("Длительность должна быть не меньше " + minDurationMinutes
                    + " минут и кратна шагу бронирования " + slotMinutes + " минут.");
        }
        ZonedDateTime businessStart = startsAt.withZoneSameInstant(businessZone);
        if (businessStart.getSecond() != 0 || businessStart.getNano() != 0
                || (businessStart.getHour() * 60 + businessStart.getMinute()) % slotMinutes != 0) {
            throw new IllegalArgumentException("Время начала должно быть кратно шагу бронирования " + slotMinutes + " минут.");
        }
        if (schedule == null || schedule.isEmpty()) throw new IllegalArgumentException("В выбранное время зал закрыт.");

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
            if (!covered) throw new IllegalArgumentException("Выбранный интервал не помещается в расписание зала. Выберите другое время или меньшую длительность.");
            cursor = next;
        }
    }
}
