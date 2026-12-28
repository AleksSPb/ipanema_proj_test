package ru.booking.booking;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ClientCreate(UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt, String name) {}
