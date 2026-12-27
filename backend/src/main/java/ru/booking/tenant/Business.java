package ru.booking.tenant;

import java.util.UUID;

public record Business(UUID id, String name, String slug, String timezone) {}
