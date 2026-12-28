package ru.booking.booking;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record Booking(UUID id, UUID businessId, UUID roomId, String roomName, OffsetDateTime startsAt,
                      OffsetDateTime endsAt, String status, BigDecimal totalPrice, int version,
                      ClientDto client, List<?> breakdown) {}
