package ru.booking.booking;

import java.time.OffsetDateTime;
import java.util.UUID;

public record SlotRequest(UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt) {}
