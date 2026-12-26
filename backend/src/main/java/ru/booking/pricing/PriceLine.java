package ru.booking.pricing;

import java.math.BigDecimal;
import java.time.ZonedDateTime;

public record PriceLine(ZonedDateTime from, ZonedDateTime to, BigDecimal pricePerHour, BigDecimal amount) {}
