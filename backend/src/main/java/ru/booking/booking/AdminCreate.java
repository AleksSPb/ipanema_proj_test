package ru.booking.booking;

import java.time.OffsetDateTime;
import java.util.UUID;

public record AdminCreate(UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt, String phone, String name) {}
