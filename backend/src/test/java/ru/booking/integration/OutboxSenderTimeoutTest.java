package ru.booking.integration;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers
@SpringBootTest(properties = {
        "app.demo-webhook.enabled=false",
        "app.webhook.poll-delay-ms=600000",
        "app.webhook.connect-timeout-ms=300",
        "app.webhook.read-timeout-ms=300"
})
class OutboxSenderTimeoutTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired OutboxSender sender;
    @Autowired WebhookRepository webhooks;
    @Autowired @Qualifier("taskScheduler") ThreadPoolTaskScheduler taskScheduler;
    @Autowired @Qualifier("webhookTaskScheduler") ThreadPoolTaskScheduler webhookTaskScheduler;

    @Test
    void hungReceiverTimesOutAndSchedulesRetry() throws Exception {
        HttpServer hung = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        hung.createContext("/events", exchange -> { /* намеренно не отвечаем */ });
        hung.start();
        try {
            UUID business = UUID.randomUUID();
            UUID event = UUID.randomUUID();
            jdbc.update("INSERT INTO business(id,name,slug,timezone) VALUES (?,?,?,?)",
                    business, "Test", "test-" + business, "UTC");
            jdbc.update("INSERT INTO webhook_endpoint(business_id,url,secret) VALUES (?,?,?)",
                    business, "http://127.0.0.1:" + hung.getAddress().getPort() + "/events", "test-webhook-secret-123456");
            jdbc.update("INSERT INTO outbox_event(id,business_id,type,payload) VALUES (?,?,?,?::jsonb)",
                    event, business, "booking.created", "{\"eventId\":\"" + event + "\"}");

            long started = System.nanoTime();
            sender.dispatch();
            Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

            assertTrue(elapsed.toMillis() < 3000, "dispatch должен завершиться по таймауту: " + elapsed);
            assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM outbox_event WHERE id=?", String.class, event));
            assertEquals(1, jdbc.queryForObject("SELECT attempts FROM outbox_event WHERE id=?", Integer.class, event));
            assertNotSame(taskScheduler, webhookTaskScheduler);
        } finally {
            hung.stop(0);
        }
    }

    @Test
    void lateCompletionAfterLeaseResetCannotOverwriteStatus() {
        UUID business = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        jdbc.update("INSERT INTO business(id,name,slug,timezone) VALUES (?,?,?,?)",
                business, "Test", "test-" + business, "UTC");
        jdbc.update("INSERT INTO outbox_event(id,business_id,type,payload) VALUES (?,?,?,?::jsonb)",
                event, business, "booking.created", "{\"eventId\":\"" + event + "\"}");

        UUID staleToken = UUID.randomUUID();
        assertEquals(1, jdbc.update("UPDATE outbox_event SET status='SENDING',claimed_at=now(),claim_token=? "
                + "WHERE id=? AND status='PENDING'", staleToken, event));
        assertEquals(0, webhooks.markSent(event, UUID.randomUUID()));
        assertEquals(0, webhooks.scheduleRetry(event, UUID.randomUUID()));
        assertEquals("SENDING", jdbc.queryForObject("SELECT status FROM outbox_event WHERE id=?", String.class, event));
        assertEquals(0, jdbc.queryForObject("SELECT attempts FROM outbox_event WHERE id=?", Integer.class, event));

        jdbc.update("UPDATE outbox_event SET claimed_at=now() - interval '6 minutes' WHERE id=?", event);
        webhooks.resetStaleSending();
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM outbox_event WHERE id=?", String.class, event));
        assertNull(jdbc.queryForObject("SELECT claimed_at FROM outbox_event WHERE id=?", java.sql.Timestamp.class, event));
        assertNull(jdbc.queryForObject("SELECT claim_token FROM outbox_event WHERE id=?", UUID.class, event));
        assertEquals(0, webhooks.markSent(event, staleToken));
        assertEquals(0, webhooks.scheduleRetry(event, staleToken));
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM outbox_event WHERE id=?", String.class, event));

        UUID newToken = UUID.randomUUID();
        assertEquals(1, jdbc.update("UPDATE outbox_event SET status='SENDING',claimed_at=now(),claim_token=? "
                + "WHERE id=? AND status='PENDING'", newToken, event));
        assertEquals(1, webhooks.markSent(event, newToken));
        assertEquals("SENT", jdbc.queryForObject("SELECT status FROM outbox_event WHERE id=?", String.class, event));
        assertEquals(1, jdbc.queryForObject("SELECT attempts FROM outbox_event WHERE id=?", Integer.class, event));
        assertNull(jdbc.queryForObject("SELECT claim_token FROM outbox_event WHERE id=?", UUID.class, event));
    }

    @Test
    void concurrentClaimBatchDoesNotGiveOneEventToTwoWorkers() throws Exception {
        UUID business = UUID.randomUUID();
        jdbc.update("INSERT INTO business(id,name,slug,timezone) VALUES (?,?,?,?)",
                business, "Test", "test-" + business, "UTC");
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            UUID id = UUID.randomUUID();
            ids.add(id);
            jdbc.update("INSERT INTO outbox_event(id,business_id,type,payload) VALUES (?,?,?,?::jsonb)",
                    id, business, "booking.created", "{\"n\":" + i + "}");
        }

        int workers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<List<WebhookRepository.ClaimedEvent>>> futures = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return webhooks.claimBatch(UUID.randomUUID(), 20);
                }));
            }
            start.countDown();

            Map<UUID, UUID> owners = new HashMap<>();
            long total = 0;
            for (Future<List<WebhookRepository.ClaimedEvent>> f : futures) {
                for (WebhookRepository.ClaimedEvent event : f.get(10, TimeUnit.SECONDS)) {
                    owners.put(event.id(), event.claimToken());
                    total++;
                }
            }

            assertEquals(total, owners.size(), "одно событие не должно попасть двум воркерам");
            assertEquals(50, ids.stream().filter(owners::containsKey).count(),
                    "все 50 событий должны быть захвачены");
            for (UUID id : ids) {
                String status = jdbc.queryForObject("SELECT status FROM outbox_event WHERE id=?", String.class, id);
                UUID token = jdbc.queryForObject("SELECT claim_token FROM outbox_event WHERE id=?", UUID.class, id);
                assertEquals("SENDING", status);
                assertEquals(owners.get(id), token);
            }
            assertTrue(webhooks.claimBatch(UUID.randomUUID(), 20).stream()
                            .noneMatch(c -> ids.contains(c.id())),
                    "уже захваченные события не должны выдаваться повторно");
        } finally {
            pool.shutdownNow();
        }
    }
}
