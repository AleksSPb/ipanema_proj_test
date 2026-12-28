package ru.booking.booking;

import java.time.OffsetDateTime;
import java.util.UUID;

public record MoveRequest(UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt, int version) {}
