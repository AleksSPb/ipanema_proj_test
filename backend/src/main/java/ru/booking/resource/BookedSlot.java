package ru.booking.resource;

import java.time.OffsetDateTime;

public record BookedSlot(OffsetDateTime startsAt, OffsetDateTime endsAt) {}
