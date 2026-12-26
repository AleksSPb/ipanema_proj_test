package ru.booking.pricing;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PricingServiceTest {
    private final PricingService pricing = new PricingService();
    private final ZoneId zone = ZoneId.of("Europe/Moscow");

    @Test
    void durationDiscountAppliesToEverySlotAndTotalRoundsToKopecks() {
        ZonedDateTime start = ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, zone); // Monday
        var quote = pricing.quote(start, start.plusHours(2), 30, List.of(
                new TariffRule(1, 600, 720, 0, new BigDecimal("100.00")),
                new TariffRule(1, 600, 720, 120, new BigDecimal("80.00"))));

        assertEquals(new BigDecimal("160.00"), quote.total());
        assertEquals(4, quote.breakdown().size());
        assertEquals(new BigDecimal("80.00"), quote.breakdown().get(0).pricePerHour());
    }

    @Test
    void choosesTariffForEachLocalWeekdayAcrossMidnight() {
        ZonedDateTime start = ZonedDateTime.of(2026, 12, 28, 23, 30, 0, 0, zone); // Monday
        var quote = pricing.quote(start, start.plusHours(1), 30, List.of(
                new TariffRule(1, 1410, 1440, 0, new BigDecimal("60.00")),
                new TariffRule(2, 0, 30, 0, new BigDecimal("120.00"))));

        assertEquals(new BigDecimal("90.00"), quote.total());
    }

    @Test
    void pricesSixHourBookingAcrossMidnightUsingEachWeekdaysTariff() {
        ZonedDateTime start = ZonedDateTime.of(2026, 12, 28, 21, 0, 0, 0, zone); // Monday to Tuesday
        var quote = pricing.quote(start, start.plusHours(6), 60, List.of(
                new TariffRule(1, 1260, 1440, 0, new BigDecimal("1000.00")),
                new TariffRule(2, 0, 180, 0, new BigDecimal("1200.00"))));

        assertEquals(new BigDecimal("6600.00"), quote.total());
        assertEquals(6, quote.breakdown().size());
    }

    @Test
    void calculatesFortyEightHourBookingForAlwaysOpenRoom() {
        ZonedDateTime start = ZonedDateTime.of(2026, 12, 28, 0, 0, 0, 0, zone);
        List<TariffRule> allDayTariffs = java.util.stream.IntStream.rangeClosed(1, 7)
                .mapToObj(day -> new TariffRule(day, 0, 1440, 0, new BigDecimal("100.00"))).toList();
        var quote = pricing.quote(start, start.plusHours(48), 60, allDayTariffs);

        assertEquals(new BigDecimal("4800.00"), quote.total());
        assertEquals(48, quote.breakdown().size());
    }

    @Test
    void missingTariffRejectsQuote() {
        ZonedDateTime start = ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, zone);
        assertThrows(IllegalArgumentException.class,
                () -> pricing.quote(start, start.plusMinutes(30), 30, List.of()));
    }
}
