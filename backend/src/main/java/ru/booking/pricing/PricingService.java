package ru.booking.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Resolves the best eligible duration tariff independently for every configured slot. */
public final class PricingService {
    private static final BigDecimal MINUTES_PER_HOUR = BigDecimal.valueOf(60);

    public Quote quote(ZonedDateTime startsAt, ZonedDateTime endsAt, int slotMinutes, List<TariffRule> tariffs) {
        if (startsAt == null || endsAt == null || !startsAt.isBefore(endsAt)) {
            throw new IllegalArgumentException("Booking end must be after start");
        }
        if (slotMinutes <= 0) throw new IllegalArgumentException("slotMinutes must be positive");
        long duration = Duration.between(startsAt.toInstant(), endsAt.toInstant()).toMinutes();
        if (duration <= 0 || duration % slotMinutes != 0) throw new IllegalArgumentException("Booking duration must align to slotMinutes");
        int durationMinutes = Math.toIntExact(duration);
        List<PriceLine> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        ZonedDateTime cursor = startsAt;
        while (cursor.toInstant().isBefore(endsAt.toInstant())) {
            ZonedDateTime next = cursor.plusMinutes(slotMinutes);
            if (next.toInstant().isAfter(endsAt.toInstant())) next = endsAt;
            int minute = cursor.getHour() * 60 + cursor.getMinute();
            int weekday = cursor.getDayOfWeek().getValue();
            TariffRule rule = tariffs.stream()
                    .filter(t -> t.covers(weekday, minute, durationMinutes))
                    .max(Comparator.comparingInt(TariffRule::minDurationMinutes)
                            .thenComparingInt(t -> t.dayOfWeek() == 0 ? 0 : 1))
                    .orElseThrow(() -> new IllegalArgumentException("На выбранное время не задан тариф."));
            int slotLength = Math.toIntExact(Duration.between(cursor.toInstant(), next.toInstant()).toMinutes());
            BigDecimal amount = rule.pricePerHour().multiply(BigDecimal.valueOf(slotLength))
                    .divide(MINUTES_PER_HOUR, 8, RoundingMode.HALF_UP);
            lines.add(new PriceLine(cursor, next, rule.pricePerHour(), amount));
            total = total.add(amount);
            cursor = next;
        }
        return new Quote(total.setScale(2, RoundingMode.HALF_UP), lines);
    }
}
