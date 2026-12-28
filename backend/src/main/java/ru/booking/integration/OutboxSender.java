package ru.booking.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.UUID;

@Service
public class OutboxSender {
    private static final Logger log = LoggerFactory.getLogger(OutboxSender.class);
    private final WebhookRepository webhooks;
    private final RestClient http = RestClient.builder().build();

    public OutboxSender(WebhookRepository webhooks) { this.webhooks = webhooks; }

    @Scheduled(fixedDelayString = "${app.webhook.poll-delay-ms:10000}")
    public void dispatch() {
        webhooks.resetStaleSending();
        webhooks.findDuePendingEvents().forEach(this::sendOne);
    }

    private void sendOne(UUID id) {
        WebhookRepository.OutboxEvent row = webhooks.findPendingWithEndpoint(id).orElse(null);
        if (row == null) {
            webhooks.failWithoutEndpoint(id);
            log.warn("webhook.failed event={} reason=no endpoint configured", id);
            return;
        }
        if (webhooks.claim(id) == 0) return;
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String signature = new String(WebhookSignature.hmac(row.secret(), timestamp + "." + row.payload()),
                java.nio.charset.StandardCharsets.UTF_8);
        try {
            http.post().uri(row.url()).header("Content-Type", "application/json")
                    .header("X-Timestamp", timestamp).header("X-Signature", signature)
                    .body(row.payload()).retrieve().toBodilessEntity();
            webhooks.markSent(id);
            log.info("webhook.sent event={} business={} type={} url={}", id, row.businessId(), row.type(), row.url());
        } catch (Exception ex) {
            webhooks.scheduleRetry(id);
            log.warn("webhook.retry event={} business={} type={} url={} error={}",
                    id, row.businessId(), row.type(), row.url(), ex.getMessage());
        }
    }
}
