package ru.booking.integration;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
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
        jdbc.update("UPDATE outbox_event SET status='PENDING',claimed_at=NULL,claim_token=NULL "
                + "WHERE status='SENDING' AND claimed_at < now() - interval '5 minutes'");
    }

    /** Атомарно захватывает пачку PENDING: конкурентные воркеры пропускают чужие заблокированные строки. */
    public List<ClaimedEvent> claimBatch(UUID token, int batchSize) {
        return jdbc.query(
                "WITH due AS ("
                        + "SELECT id FROM outbox_event WHERE status='PENDING' AND next_attempt_at <= now() "
                        + "ORDER BY next_attempt_at LIMIT ? FOR UPDATE SKIP LOCKED), "
                        + "claimed AS ("
                        + "UPDATE outbox_event o SET status='SENDING',claimed_at=now(),claim_token=? "
                        + "FROM due WHERE o.id=due.id "
                        + "RETURNING o.id,o.business_id,o.type,o.payload::text AS payload,o.claim_token) "
                        + "SELECT c.id,c.claim_token,c.business_id,c.type,c.payload,e.url,e.secret "
                        + "FROM claimed c LEFT JOIN webhook_endpoint e ON e.business_id=c.business_id "
                        + "ORDER BY c.id",
                (rs, rowNum) -> new ClaimedEvent(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7)),
                batchSize, token);
    }

    public int failWithoutEndpoint(UUID id, UUID token) {
        return jdbc.update("UPDATE outbox_event SET status='FAILED',attempts=attempts+1,claimed_at=NULL,claim_token=NULL "
                + "WHERE id=? AND status='SENDING' AND claim_token=?", id, token);
    }

    public int markSent(UUID id, UUID token) {
        return jdbc.update("UPDATE outbox_event SET status='SENT',attempts=attempts+1,claim_token=NULL "
                + "WHERE id=? AND status='SENDING' AND claim_token=?", id, token);
    }

    public int scheduleRetry(UUID id, UUID token) {
        return jdbc.update("UPDATE outbox_event SET attempts=attempts+1,status=CASE WHEN attempts+1 >= 8 THEN 'FAILED' ELSE 'PENDING' END,"
                + "claimed_at=NULL,claim_token=NULL,next_attempt_at=now() + (interval '1 minute' * power(2, least(attempts,6))) "
                + "WHERE id=? AND status='SENDING' AND claim_token=?", id, token);
    }

    public record ClaimedEvent(UUID id, UUID claimToken, UUID businessId, String type,
                               String payload, String url, String secret) {}
}
