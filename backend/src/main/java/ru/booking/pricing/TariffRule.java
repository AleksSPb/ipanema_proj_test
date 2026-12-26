package ru.booking.pricing;

import java.math.BigDecimal;

/** Hourly price for a local weekday/time interval and a minimum booking duration. */
public record TariffRule(int dayOfWeek, int fromMinute, int toMinute,
                         int minDurationMinutes, BigDecimal pricePerHour) {
    public TariffRule {
        if (dayOfWeek < 0 || dayOfWeek > 7) throw new IllegalArgumentException("dayOfWeek must be between 0 and 7");
        if (fromMinute < 0 || toMinute > 1440 || fromMinute >= toMinute) {
            throw new IllegalArgumentException("Tariff interval must be a positive interval within a day");
        }
        if (minDurationMinutes < 0) throw new IllegalArgumentException("minDurationMinutes cannot be negative");
        if (pricePerHour == null || pricePerHour.signum() < 0) throw new IllegalArgumentException("pricePerHour cannot be negative");
    }

    boolean covers(int weekday, int minute, int durationMinutes) {
        return (dayOfWeek == 0 || dayOfWeek == weekday) && fromMinute <= minute && minute < toMinute
                && minDurationMinutes <= durationMinutes;
    }
}
