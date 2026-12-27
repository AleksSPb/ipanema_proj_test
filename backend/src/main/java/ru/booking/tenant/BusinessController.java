package ru.booking.tenant;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/businesses")
public class BusinessController {
    private final BusinessService service;

    public BusinessController(BusinessService service) { this.service = service; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BusinessDto create(@AuthenticationPrincipal UUID userId, @RequestBody BusinessCreate request) {
        return service.create(userId, request);
    }

    /** Compatibility bridge for the webhook-receiving controller, left intentionally untouched. */
    public static void requireMember(JdbcTemplate jdbc, UUID businessId, UUID userId) {
        BusinessRepository.requireMember(jdbc, businessId, userId);
    }

    public record BusinessCreate(String name, String slug, String timezone) {}
}
