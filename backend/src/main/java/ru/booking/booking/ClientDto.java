package ru.booking.booking;

import java.util.UUID;

public record ClientDto(UUID id, String name, String phone) {}
