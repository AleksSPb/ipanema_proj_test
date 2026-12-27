package ru.booking.resource;

public record RoomUpdate(String name, int slotMinutes, int minDurationMinutes, boolean active) {}
