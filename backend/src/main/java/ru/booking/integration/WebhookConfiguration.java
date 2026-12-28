package ru.booking.integration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class WebhookConfiguration {
    @Bean
    RestClient webhookRestClient(
            @Value("${app.webhook.connect-timeout-ms:2000}") int connectTimeoutMs,
            @Value("${app.webhook.read-timeout-ms:5000}") int readTimeoutMs) {
        Assert.isTrue(connectTimeoutMs > 0 && readTimeoutMs > 0
                        && connectTimeoutMs + readTimeoutMs < 300_000,
                "Webhook HTTP timeouts must be positive and below the 5-minute claim lease");
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return RestClient.builder().requestFactory(factory).build();
    }

    /** Общий планировщик для прочих @Scheduled: зависший outbox не блокирует их. */
    @Bean
    ThreadPoolTaskScheduler taskScheduler(@Value("${spring.task.scheduling.pool.size:1}") int poolSize) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(poolSize);
        scheduler.setThreadNamePrefix("scheduling-");
        scheduler.initialize();
        return scheduler;
    }

    @Bean
    ThreadPoolTaskScheduler webhookTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("outbox-sender-");
        scheduler.initialize();
        return scheduler;
    }
}
