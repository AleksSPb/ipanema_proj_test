package ru.booking.resource;

public record RoomCreate(String name, int slotMinutes, int minDurationMinutes) {}
