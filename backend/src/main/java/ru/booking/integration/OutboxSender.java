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
    private static final int BATCH_SIZE = 20;
    private final WebhookRepository webhooks;
    private final RestClient http;

    public OutboxSender(WebhookRepository webhooks, RestClient webhookRestClient) {
        this.webhooks = webhooks;
        this.http = webhookRestClient;
    }

    @Scheduled(fixedDelayString = "${app.webhook.poll-delay-ms:10000}", scheduler = "webhookTaskScheduler")
    public void dispatch() {
        webhooks.resetStaleSending();
        webhooks.claimBatch(UUID.randomUUID(), BATCH_SIZE).forEach(this::sendOne);
    }

    private void sendOne(WebhookRepository.ClaimedEvent row) {
        UUID id = row.id();
        UUID token = row.claimToken();
        if (row.url() == null || row.secret() == null) {
            if (webhooks.failWithoutEndpoint(id, token) > 0) {
                log.warn("webhook.failed event={} reason=no endpoint configured", id);
            } else {
                log.warn("webhook.lease-lost event={} business={} type={} reason=no endpoint configured",
                        id, row.businessId(), row.type());
            }
            return;
        }
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String signature = new String(WebhookSignature.hmac(row.secret(), timestamp + "." + row.payload()),
                java.nio.charset.StandardCharsets.UTF_8);
        try {
            http.post().uri(row.url()).header("Content-Type", "application/json")
                    .header("X-Timestamp", timestamp).header("X-Signature", signature)
                    .body(row.payload()).retrieve().toBodilessEntity();
            if (webhooks.markSent(id, token) == 0) {
                log.warn("webhook.lease-lost event={} business={} type={} url={} reason=late success",
                        id, row.businessId(), row.type(), row.url());
                return;
            }
            log.info("webhook.sent event={} business={} type={} url={}", id, row.businessId(), row.type(), row.url());
        } catch (Exception ex) {
            if (webhooks.scheduleRetry(id, token) == 0) {
                log.warn("webhook.lease-lost event={} business={} type={} url={} reason=late failure",
                        id, row.businessId(), row.type(), row.url());
                return;
            }
            log.warn("webhook.retry event={} business={} type={} url={} error={}",
                    id, row.businessId(), row.type(), row.url(), ex.getMessage());
        }
    }
}
