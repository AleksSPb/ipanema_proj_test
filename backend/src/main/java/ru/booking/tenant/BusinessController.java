package ru.booking.tenant;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.ZoneId;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/businesses")
public class BusinessController {
    private final JdbcTemplate jdbc;
    public BusinessController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public BusinessDto create(@AuthenticationPrincipal UUID userId, @RequestBody BusinessCreate request) {
        if (request.name() == null || request.name().isBlank() || request.slug() == null
                || !request.slug().matches("[a-z0-9-]+") || request.timezone() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid business fields");
        }
        try { ZoneId.of(request.timezone()); } catch (Exception e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown timezone"); }
        try {
            BusinessDto business = jdbc.queryForObject("INSERT INTO business(name,slug,timezone) VALUES (?,?,?) RETURNING id,name,slug,timezone",
                    (rs, row) -> new BusinessDto(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("slug"), rs.getString("timezone")),
                    request.name().trim(), request.slug(), request.timezone());
            jdbc.update("INSERT INTO business_member(business_id,user_id,role) VALUES (?,?,'OWNER')", business.id(), userId);
            return business;
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Business slug already exists");
        }
    }

    public static void requireMember(JdbcTemplate jdbc, UUID businessId, UUID userId) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM business_member WHERE business_id=? AND user_id=?", Integer.class, businessId, userId);
        if (count == null || count == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
    }

    public record BusinessCreate(String name, String slug, String timezone) {}
    public record BusinessDto(UUID id, String name, String slug, String timezone) {}
}
