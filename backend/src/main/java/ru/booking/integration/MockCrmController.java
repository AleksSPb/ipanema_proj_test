package ru.booking.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.UUID;

@RestController
@Profile("demo")
@RequestMapping("/mock-crm")
public class MockCrmController {
    private static final Logger log = LoggerFactory.getLogger(MockCrmController.class);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final IntegrationController integration;
    private final String demoSecret;

    public MockCrmController(JdbcTemplate jdbc, ObjectMapper json, IntegrationController integration,
                             @Value("${app.demo-webhook.secret:demo-webhook-secret-change-me}") String demoSecret) {
        this.jdbc = jdbc; this.json = json; this.integration = integration; this.demoSecret = demoSecret;
    }

    @PostMapping("/events")
    public ResponseEntity<Void> receive(@RequestHeader("X-Timestamp") String timestamp,
                                        @RequestHeader("X-Signature") String signature,
                                        @RequestBody String event) {
        long epoch;
        try { epoch = Long.parseLong(timestamp); }
        catch (NumberFormatException ex) { throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid X-Timestamp"); }
        if (Math.abs(Instant.now().getEpochSecond() - epoch) > 300
                || !MessageDigest.isEqual(IntegrationController.hmac(demoSecret, timestamp + "." + event),
                        signature.toLowerCase().getBytes(StandardCharsets.UTF_8))) {
            log.warn("mock-crm.rejected reason=invalid signature or stale timestamp");
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid webhook signature");
        }
        log.info("mock-crm.received outgoing event: {}", event);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/send/{bid}")
    public ResponseEntity<Void> sendIncoming(@PathVariable UUID bid, @RequestBody IntegrationController.IncomingEvent event) {
        String secret = jdbc.query("SELECT secret FROM webhook_endpoint WHERE business_id=?", rs -> rs.next() ? rs.getString(1) : null, bid);
        if (secret == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Webhook is not configured");
        try {
            byte[] body = json.writeValueAsBytes(event);
            String timestamp = Long.toString(Instant.now().getEpochSecond());
            String signature = new String(IntegrationController.hmac(secret, timestamp + "." + new String(body, StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
            return integration.incoming(bid, timestamp, signature, body);
        } catch (Exception ex) {
            throw new IllegalStateException("Could not send demo event", ex);
        }
    }
}
