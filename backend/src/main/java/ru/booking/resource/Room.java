package ru.booking.resource;

import java.util.UUID;

public record Room(UUID id, String name, int slotMinutes, int minDurationMinutes, boolean active) {}
