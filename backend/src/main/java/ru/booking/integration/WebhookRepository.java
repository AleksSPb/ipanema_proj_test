package ru.booking.integration;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public class WebhookRepository {
    private final JdbcTemplate jdbc;

    public WebhookRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void insertEndpoint(UUID businessId, String url, String secret) {
        jdbc.update("INSERT INTO webhook_endpoint(business_id,url,secret) VALUES (?,?,?)", businessId, url, secret);
    }
}
