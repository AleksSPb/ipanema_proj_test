package ru.booking.tenant;

import ru.booking.common.ApiErrors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class BusinessRepository {
    private final JdbcTemplate jdbc;

    public BusinessRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Optional<Business> findBySlug(String slug) {
        return jdbc.query("SELECT id,name,slug,timezone FROM business WHERE slug=?",
                (rs, row) -> new Business(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("slug"), rs.getString("timezone")), slug).stream().findFirst();
    }

    public List<Business> findByUser(UUID userId) {
        return jdbc.query("SELECT b.id,b.name,b.slug,b.timezone FROM business b JOIN business_member m ON m.business_id=b.id WHERE m.user_id=? ORDER BY b.name",
                (rs, row) -> new Business(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("slug"), rs.getString("timezone")), userId);
    }

    public Business insert(String name, String slug, String timezone) {
        return jdbc.queryForObject("INSERT INTO business(name,slug,timezone) VALUES (?,?,?) RETURNING id,name,slug,timezone",
                (rs, row) -> new Business(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("slug"), rs.getString("timezone")), name, slug, timezone);
    }

    public void insertMember(UUID businessId, UUID userId) {
        jdbc.update("INSERT INTO business_member(business_id,user_id,role) VALUES (?,?,'OWNER')", businessId, userId);
    }

    public String timezoneById(UUID businessId) {
        return jdbc.queryForObject("SELECT timezone FROM business WHERE id=?", String.class, businessId);
    }

    public String nameById(UUID businessId) {
        return jdbc.queryForObject("SELECT name FROM business WHERE id=?", String.class, businessId);
    }

    public boolean isMember(UUID businessId, UUID userId) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM business_member WHERE business_id=? AND user_id=?",
                Integer.class, businessId, userId);
        return count != null && count > 0;
    }

    public static void requireMember(JdbcTemplate jdbc, UUID businessId, UUID userId) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM business_member WHERE business_id=? AND user_id=?",
                Integer.class, businessId, userId);
        if (count == null || count == 0) throw ApiErrors.notFound("Business not found");
    }
}
