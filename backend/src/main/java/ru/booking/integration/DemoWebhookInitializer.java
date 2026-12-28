package ru.booking.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@Profile("demo")
public class DemoWebhookInitializer {
    private static final Logger log = LoggerFactory.getLogger(DemoWebhookInitializer.class);
    private final WebhookRepository webhooks;
    private final boolean enabled;
    private final String url;
    private final String secret;

    public DemoWebhookInitializer(WebhookRepository webhooks,
                                  @Value("${app.demo-webhook.enabled:false}") boolean enabled,
                                  @Value("${app.demo-webhook.url:}") String url,
                                  @Value("${app.demo-webhook.secret:}") String secret) {
        this.webhooks = webhooks; this.enabled = enabled; this.url = url; this.secret = secret;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void configureExistingBusinesses() {
        if (!enabled) return;
        int added = webhooks.configureMissingEndpoints(url, secret);
        if (added > 0) log.info("demo webhook configured for {} existing business(es) url={}", added, url);
    }
}
