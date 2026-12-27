package ru.booking.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import ru.booking.tenant.BusinessController;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class IntegrationController {
    private static final Logger log = LoggerFactory.getLogger(IntegrationController.class);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public IntegrationController(JdbcTemplate jdbc, ObjectMapper json) { this.jdbc = jdbc; this.json = json; }

    @PutMapping("/businesses/{bid}/webhook")
    public ResponseEntity<Void> setWebhook(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid,
                                           @RequestBody WebhookConfig request) {
        BusinessController.requireMember(jdbc, bid, userId);
        if (request.url() == null || request.secret() == null || request.secret().length() < 16) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Webhook URL and a secret of at least 16 characters are required");
        }
        try {
            java.net.URI uri = java.net.URI.create(request.url());
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) throw new IllegalArgumentException();
            if (uri.getHost() == null) throw new IllegalArgumentException();
        } catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Webhook URL must be an absolute HTTP URL"); }
        jdbc.update("INSERT INTO webhook_endpoint(business_id,url,secret) VALUES (?,?,?) ON CONFLICT(business_id) DO UPDATE SET url=excluded.url,secret=excluded.secret",
                bid, request.url(), request.secret());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/integration/{bid}/webhooks")
    @Transactional
    public ResponseEntity<Void> incoming(@PathVariable UUID bid, @RequestHeader("X-Timestamp") String timestamp,
                                         @RequestHeader("X-Signature") String signature, @RequestBody byte[] rawBody) {
        String secret = jdbc.query("SELECT secret FROM webhook_endpoint WHERE business_id=?", rs -> rs.next() ? rs.getString(1) : null, bid);
        if (secret == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Webhook is not configured");
        long epoch;
        try { epoch = Long.parseLong(timestamp); } catch (NumberFormatException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid X-Timestamp"); }
        if (Math.abs(Instant.now().getEpochSecond() - epoch) > 300) {
            log.warn("webhook.incoming.rejected business={} reason=stale timestamp", bid);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Webhook timestamp is stale");
        }
        if (!MessageDigest.isEqual(hmac(secret, timestamp + "." + new String(rawBody, StandardCharsets.UTF_8)), signature.toLowerCase().getBytes(StandardCharsets.UTF_8))) {
            log.warn("webhook.incoming.rejected business={} reason=invalid signature", bid);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid webhook signature");
        }
        IncomingEvent event;
        try { event = json.readValue(rawBody, IncomingEvent.class); }
        catch (Exception ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid event JSON"); }
        if (event.eventId() == null || event.type() == null || event.bookingId() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Incomplete event");
        Integer inserted = jdbc.query("INSERT INTO inbox_event(business_id,event_id) VALUES (?,?) ON CONFLICT DO NOTHING RETURNING 1",
                rs -> rs.next() ? rs.getInt(1) : null, bid, event.eventId());
        if (inserted == null) {
            log.info("webhook.incoming.duplicate business={} event={} type={}", bid, event.eventId(), event.type());
            return ResponseEntity.ok().build();
        }
        String targetStatus = event.status() == null ? ("booking.cancelled".equals(event.type()) ? "CANCELLED" : null) : event.status();
        if (!"COMPLETED".equals(targetStatus) && !"CANCELLED".equals(targetStatus)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported booking status");
        int changed = jdbc.update("UPDATE booking SET status=?,version=version+1 WHERE business_id=? AND id=? AND status='CONFIRMED'", targetStatus, bid, event.bookingId());
        if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "Booking is missing or cannot transition from its current status");
        log.info("webhook.incoming business={} event={} type={} booking={} status={}", bid, event.eventId(), event.type(), event.bookingId(), targetStatus);
        return ResponseEntity.ok().build();
    }

    public static byte[] hmac(String secret, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8))).getBytes(StandardCharsets.UTF_8);
        } catch (Exception ex) { throw new IllegalStateException("Could not sign webhook", ex); }
    }

    public record WebhookConfig(String url, String secret) {}
    public record IncomingEvent(String eventId, String type, UUID bookingId, String status) {}
}
