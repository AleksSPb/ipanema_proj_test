package ru.booking.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Profile("demo")
public class DemoWebhookInitializer {
    private static final Logger log = LoggerFactory.getLogger(DemoWebhookInitializer.class);
    private final JdbcTemplate jdbc;
    private final boolean enabled;
    private final String url;
    private final String secret;

    public DemoWebhookInitializer(JdbcTemplate jdbc,
                                  @Value("${app.demo-webhook.enabled:false}") boolean enabled,
                                  @Value("${app.demo-webhook.url:}") String url,
                                  @Value("${app.demo-webhook.secret:}") String secret) {
        this.jdbc = jdbc; this.enabled = enabled; this.url = url; this.secret = secret;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void configureExistingBusinesses() {
        if (!enabled) return;
        int added = jdbc.update("INSERT INTO webhook_endpoint(business_id,url,secret) "
                + "SELECT b.id,?,? FROM business b WHERE NOT EXISTS (SELECT 1 FROM webhook_endpoint e WHERE e.business_id=b.id)", url, secret);
        if (added > 0) log.info("demo webhook configured for {} existing business(es) url={}", added, url);
    }
}
