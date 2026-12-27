package ru.booking.tenant;

import java.util.UUID;

public record BusinessDto(UUID id, String name, String slug, String timezone) {
    public static BusinessDto from(Business business) {
        return new BusinessDto(business.id(), business.name(), business.slug(), business.timezone());
    }
}
