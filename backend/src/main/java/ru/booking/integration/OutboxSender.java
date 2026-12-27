package ru.booking.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class OutboxSender {
    private static final Logger log = LoggerFactory.getLogger(OutboxSender.class);
    private final JdbcTemplate jdbc;
    private final RestClient http = RestClient.builder().build();

    public OutboxSender(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Scheduled(fixedDelayString = "${app.webhook.poll-delay-ms:10000}")
    public void dispatch() {
        jdbc.update("UPDATE outbox_event SET status='PENDING' WHERE status='SENDING' AND claimed_at < now() - interval '5 minutes'");
        List<UUID> ids = jdbc.query("SELECT id FROM outbox_event WHERE status='PENDING' AND next_attempt_at <= now() ORDER BY next_attempt_at LIMIT 20",
                (rs, row) -> rs.getObject(1, UUID.class));
        ids.forEach(this::sendOne);
    }

    private void sendOne(UUID id) {
        Outbox row = jdbc.query("SELECT o.business_id,o.type,o.payload::text,e.url,e.secret FROM outbox_event o JOIN webhook_endpoint e ON e.business_id=o.business_id WHERE o.id=? AND o.status='PENDING'",
                rs -> rs.next() ? new Outbox(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)) : null, id);
        if (row == null) {
            jdbc.update("UPDATE outbox_event SET status='FAILED',attempts=attempts+1 WHERE id=? AND status='PENDING'", id);
            log.warn("webhook.failed event={} reason=no endpoint configured", id);
            return;
        }
        int claimed = jdbc.update("UPDATE outbox_event SET status='SENDING',claimed_at=now() WHERE id=? AND status='PENDING'", id);
        if (claimed == 0) return;
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String signature = new String(IntegrationController.hmac(row.secret(), timestamp + "." + row.payload()), java.nio.charset.StandardCharsets.UTF_8);
        try {
            http.post().uri(row.url()).header("Content-Type", "application/json")
                    .header("X-Timestamp", timestamp).header("X-Signature", signature)
                    .body(row.payload()).retrieve().toBodilessEntity();
            jdbc.update("UPDATE outbox_event SET status='SENT',attempts=attempts+1 WHERE id=?", id);
            log.info("webhook.sent event={} business={} type={} url={}", id, row.businessId(), row.type(), row.url());
        } catch (Exception ex) {
            jdbc.update("UPDATE outbox_event SET attempts=attempts+1,status=CASE WHEN attempts+1 >= 8 THEN 'FAILED' ELSE 'PENDING' END,claimed_at=NULL,next_attempt_at=now() + (interval '1 minute' * power(2, least(attempts,6))) WHERE id=?", id);
            log.warn("webhook.retry event={} business={} type={} url={} error={}", id, row.businessId(), row.type(), row.url(), ex.getMessage());
        }
    }

    private record Outbox(UUID businessId, String type, String payload, String url, String secret) {}
}
