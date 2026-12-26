package ru.booking.pricing;

import java.math.BigDecimal;
import java.util.List;

public record Quote(BigDecimal total, List<PriceLine> breakdown) {
    public Quote {
        breakdown = List.copyOf(breakdown);
    }
}
