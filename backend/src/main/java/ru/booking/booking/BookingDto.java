package ru.booking.booking;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record BookingDto(UUID id, UUID roomId, String roomName, OffsetDateTime startsAt, OffsetDateTime endsAt,
                         String status, BigDecimal totalPrice, int version, ClientDto client, List<?> breakdown) {
    public static BookingDto from(Booking booking) {
        return new BookingDto(booking.id(), booking.roomId(), booking.roomName(), booking.startsAt(),
                booking.endsAt(), booking.status(), booking.totalPrice(), booking.version(),
                booking.client(), booking.breakdown());
    }
}
