package ru.booking.integration;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class WebhookRepository {
    private final JdbcTemplate jdbc;

    public WebhookRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void insertEndpoint(UUID businessId, String url, String secret) {
        jdbc.update("INSERT INTO webhook_endpoint(business_id,url,secret) VALUES (?,?,?)", businessId, url, secret);
    }

    public int configureMissingEndpoints(String url, String secret) {
        return jdbc.update("INSERT INTO webhook_endpoint(business_id,url,secret) "
                + "SELECT b.id,?,? FROM business b WHERE NOT EXISTS (SELECT 1 FROM webhook_endpoint e WHERE e.business_id=b.id)", url, secret);
    }

    public void resetStaleSending() {
        jdbc.update("UPDATE outbox_event SET status='PENDING' WHERE status='SENDING' AND claimed_at < now() - interval '5 minutes'");
    }

    public List<UUID> findDuePendingEvents() {
        return jdbc.query("SELECT id FROM outbox_event WHERE status='PENDING' AND next_attempt_at <= now() ORDER BY next_attempt_at LIMIT 20",
                (rs, row) -> rs.getObject(1, UUID.class));
    }

    public Optional<OutboxEvent> findPendingWithEndpoint(UUID id) {
        return jdbc.query("SELECT o.business_id,o.type,o.payload::text,e.url,e.secret FROM outbox_event o "
                        + "JOIN webhook_endpoint e ON e.business_id=o.business_id WHERE o.id=? AND o.status='PENDING'",
                rs -> rs.next() ? Optional.of(new OutboxEvent(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getString(5))) : Optional.empty(), id);
    }

    public void failWithoutEndpoint(UUID id) {
        jdbc.update("UPDATE outbox_event SET status='FAILED',attempts=attempts+1 WHERE id=? AND status='PENDING'", id);
    }

    public int claim(UUID id) {
        return jdbc.update("UPDATE outbox_event SET status='SENDING',claimed_at=now() WHERE id=? AND status='PENDING'", id);
    }

    public void markSent(UUID id) {
        jdbc.update("UPDATE outbox_event SET status='SENT',attempts=attempts+1 WHERE id=?", id);
    }

    public void scheduleRetry(UUID id) {
        jdbc.update("UPDATE outbox_event SET attempts=attempts+1,status=CASE WHEN attempts+1 >= 8 THEN 'FAILED' ELSE 'PENDING' END,"
                + "claimed_at=NULL,next_attempt_at=now() + (interval '1 minute' * power(2, least(attempts,6))) WHERE id=?", id);
    }

    public record OutboxEvent(UUID businessId, String type, String payload, String url, String secret) {}
}
