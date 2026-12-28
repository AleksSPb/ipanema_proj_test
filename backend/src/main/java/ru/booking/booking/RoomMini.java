package ru.booking.booking;

import java.util.UUID;

public record RoomMini(UUID id, String name, int slotMinutes, int minDurationMinutes, boolean active) {}
