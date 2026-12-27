package ru.booking.resource;

import java.util.UUID;

public record RoomDto(UUID id, String name, int slotMinutes, int minDurationMinutes, boolean active) {}
