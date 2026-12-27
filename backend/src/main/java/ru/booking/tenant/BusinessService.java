package ru.booking.tenant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.booking.common.ApiErrors;
import ru.booking.integration.WebhookRepository;

import java.time.ZoneId;
import java.util.UUID;

@Service
public class BusinessService {
    private static final Logger log = LoggerFactory.getLogger(BusinessService.class);
    private final BusinessRepository businesses;
    private final WebhookRepository webhooks;
    private final boolean demoWebhookEnabled;
    private final String demoWebhookUrl;
    private final String demoWebhookSecret;

    public BusinessService(BusinessRepository businesses, WebhookRepository webhooks,
                           @Value("${app.demo-webhook.enabled:false}") boolean demoWebhookEnabled,
                           @Value("${app.demo-webhook.url:}") String demoWebhookUrl,
                           @Value("${app.demo-webhook.secret:}") String demoWebhookSecret) {
        this.businesses = businesses;
        this.webhooks = webhooks;
        this.demoWebhookEnabled = demoWebhookEnabled;
        this.demoWebhookUrl = demoWebhookUrl;
        this.demoWebhookSecret = demoWebhookSecret;
    }

    @Transactional
    public BusinessDto create(UUID userId, BusinessCreate request) {
        if (request.name() == null || request.name().isBlank() || request.slug() == null
                || !request.slug().matches("[a-z0-9-]+") || request.timezone() == null) {
            throw ApiErrors.bad("Invalid business fields");
        }
        try { ZoneId.of(request.timezone()); } catch (Exception e) { throw ApiErrors.bad("Unknown timezone"); }
        try {
            Business business = businesses.insert(request.name().trim(), request.slug(), request.timezone());
            businesses.insertMember(business.id(), userId);
            if (demoWebhookEnabled) {
                webhooks.insertEndpoint(business.id(), demoWebhookUrl, demoWebhookSecret);
                log.info("demo webhook configured business={} url={}", business.id(), demoWebhookUrl);
            }
            return BusinessDto.from(business);
        } catch (DuplicateKeyException e) {
            throw ApiErrors.conflict("Business slug already exists");
        }
    }

    public void requireMember(UUID businessId, UUID userId) {
        if (!businesses.isMember(businessId, userId)) throw ApiErrors.notFound("Business not found");
    }

    public Business bySlug(String slug) {
        return businesses.findBySlug(slug).orElseThrow(() -> ApiErrors.notFound("Business not found"));
    }

    public String timezoneById(UUID businessId) {
        return businesses.timezoneById(businessId);
    }

    public String nameById(UUID businessId) {
        return businesses.nameById(businessId);
    }
}
