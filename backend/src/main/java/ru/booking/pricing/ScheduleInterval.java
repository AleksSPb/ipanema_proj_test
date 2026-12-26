package ru.booking.pricing;

/** A weekly opening interval. Day numbers follow ISO-8601: Monday=1, Sunday=7. */
public record ScheduleInterval(int dayOfWeek, int openMinute, int closeMinute) {
    public ScheduleInterval {
        if (dayOfWeek < 1 || dayOfWeek > 7) throw new IllegalArgumentException("dayOfWeek must be between 1 and 7");
        if (openMinute < 0 || closeMinute > 1440 || openMinute >= closeMinute) {
            throw new IllegalArgumentException("Opening interval must be a positive interval within a day");
        }
    }
}
