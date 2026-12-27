package ru.booking.identity;

import java.util.UUID;

public record User(UUID id, String phone, String name) {}
