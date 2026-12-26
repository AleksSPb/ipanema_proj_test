package ru.booking.booking;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import ru.booking.integration.IntegrationController;

import java.time.OffsetDateTime;
import java.time.LocalDate;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Testcontainers
@SpringBootTest
class BookingDatabaseTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired IntegrationController integration;
    @Autowired BookingController bookings;
    @Autowired ObjectMapper json;
    private UUID business;
    private UUID room;
    private UUID client;
    private OffsetDateTime start;

    @BeforeEach
    void setUp() {
        business = UUID.randomUUID(); room = UUID.randomUUID(); client = UUID.randomUUID();
        start = OffsetDateTime.parse("2027-01-04T10:00:00+03:00");
        jdbc.update("INSERT INTO app_user(id,phone,name) VALUES (?,?,?)", client, "+7" + Math.abs(client.getMostSignificantBits() % 1_000_000_000L), "Client");
        jdbc.update("INSERT INTO business(id,name,slug,timezone) VALUES (?,?,?,?)", business, "Test", "test-" + business, "Europe/Moscow");
        jdbc.update("INSERT INTO room(id,business_id,name,slot_minutes,min_duration_minutes) VALUES (?,?,?,?,?)", room, business, "Hall", 30, 30);
        jdbc.update("INSERT INTO webhook_endpoint(business_id,url,secret) VALUES (?,?,?)", business, "http://localhost/mock", "test-webhook-secret-123456");
    }

    @Test
    void rejectsOverlapAndAllowsAdjacentBookings() {
        insert(start, start.plusHours(1), "CONFIRMED", business, room, client);
        assertThrows(DataIntegrityViolationException.class,
                () -> insert(start.plusMinutes(30), start.plusMinutes(90), "CONFIRMED", business, room, UUID.randomUUID()));
        insert(start.plusHours(1), start.plusHours(2), "CONFIRMED", business, room, UUID.randomUUID());
    }

    @Test
    void cancelledBookingImmediatelyReleasesItsTime() {
        UUID id = insert(start, start.plusHours(1), "CONFIRMED", business, room, client);
        jdbc.update("UPDATE booking SET status='CANCELLED' WHERE id=?", id);
        insert(start, start.plusHours(1), "CONFIRMED", business, room, UUID.randomUUID());
    }

    @Test
    void compositeTenantForeignKeyRejectsRoomFromAnotherBusiness() {
        UUID otherBusiness = UUID.randomUUID();
        jdbc.update("INSERT INTO business(id,name,slug,timezone) VALUES (?,?,?,?)", otherBusiness, "Other", "other-" + otherBusiness, "Europe/Moscow");
        assertThrows(DataIntegrityViolationException.class,
                () -> insert(start, start.plusMinutes(30), "CONFIRMED", otherBusiness, room, client));
    }

    @Test
    void concurrentRequestsCannotBookOverlappingTime() throws Exception {
        int requests = 8;
        var executor = Executors.newFixedThreadPool(requests);
        CountDownLatch ready = new CountDownLatch(requests);
        CountDownLatch fire = new CountDownLatch(1);
        AtomicInteger success = new AtomicInteger();
        List<java.util.concurrent.Future<?>> jobs = new ArrayList<>();
        try {
            for (int i = 0; i < requests; i++) jobs.add(executor.submit(() -> {
                ready.countDown();
                try {
                    fire.await();
                    transactions.executeWithoutResult(status -> insert(start, start.plusMinutes(30), "CONFIRMED", business, room, UUID.randomUUID()));
                    success.incrementAndGet();
                } catch (DataAccessException ignored) {
                    // The PostgreSQL exclusion constraint is the concurrency gate.
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            if (!ready.await(10, TimeUnit.SECONDS)) throw new AssertionError("Workers did not become ready");
            fire.countDown();
            for (var job : jobs) job.get(20, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
        assertEquals(1, success.get());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM booking WHERE business_id=? AND status='CONFIRMED'", Integer.class, business));
    }

    @Test
    void incomingWebhookIsSignedAndDuplicateDeliveryDoesNotRepeatTransition() throws Exception {
        UUID booking = insert(start, start.plusMinutes(30), "CONFIRMED", business, room, client);
        var event = new IntegrationController.IncomingEvent("event-1", "booking.status_changed", booking, "COMPLETED");
        byte[] raw = json.writeValueAsBytes(event);
        String timestamp = Long.toString(java.time.Instant.now().getEpochSecond());
        String signature = new String(IntegrationController.hmac("test-webhook-secret-123456", timestamp + "." + new String(raw, java.nio.charset.StandardCharsets.UTF_8)), java.nio.charset.StandardCharsets.UTF_8);

        integration.incoming(business, timestamp, signature, raw);
        integration.incoming(business, timestamp, signature, raw);

        assertEquals("COMPLETED", jdbc.queryForObject("SELECT status FROM booking WHERE id=?", String.class, booking));
        assertEquals(1, jdbc.queryForObject("SELECT version FROM booking WHERE id=?", Integer.class, booking));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM inbox_event WHERE business_id=? AND event_id='event-1'", Integer.class, business));
    }

    @Test
    void incomingWebhookRejectsInvalidSignatureAndOldTimestamp() throws Exception {
        var event = new IntegrationController.IncomingEvent("event-2", "booking.cancelled", UUID.randomUUID(), "CANCELLED");
        byte[] raw = json.writeValueAsBytes(event);
        String now = Long.toString(java.time.Instant.now().getEpochSecond());
        assertThrows(ResponseStatusException.class, () -> integration.incoming(business, now, "bad", raw));
        assertThrows(ResponseStatusException.class, () -> integration.incoming(business, "1", "bad", raw));
    }

    @Test
    void idempotencyReturnsTheSameBookingAndRejectsChangedBodyOrClient() {
        jdbc.update("INSERT INTO room_schedule(business_id,room_id,day_of_week,open_minute,close_minute) VALUES (?,?,?,?,?)", business, room, 1, 600, 660);
        jdbc.update("INSERT INTO tariff_rule(business_id,room_id,day_of_week,from_minute,to_minute,min_duration_minutes,price_per_hour) VALUES (?,?,?,?,?,?,?)",
                business, room, 1, 600, 660, 0, new BigDecimal("100.00"));
        String slug = "test-" + business;
        OffsetDateTime from = OffsetDateTime.parse("2027-01-04T10:00:00+03:00");
        var body = new BookingController.ClientCreate(room, from, from.plusHours(1), "Client");
        var created = bookings.createClient(client, slug, "request-1", body);
        var duplicate = bookings.createClient(client, slug, "request-1", body);
        assertEquals(created.id(), duplicate.id());

        var changedBody = new BookingController.ClientCreate(room, from, from.plusHours(1), "Different name");
        assertThrows(ResponseStatusException.class, () -> bookings.createClient(client, slug, "request-1", changedBody));
        UUID anotherClient = UUID.randomUUID();
        jdbc.update("INSERT INTO app_user(id,phone,name) VALUES (?,?,?)", anotherClient, "+1" + anotherClient.toString().replace("-", ""), "Other");
        assertThrows(ResponseStatusException.class, () -> bookings.createClient(anotherClient, slug, "request-1", body));
    }

    @Test
    void createsAndPricesFortyEightHourBookingForAlwaysOpenRoom() {
        for (int day = 1; day <= 7; day++) {
            jdbc.update("INSERT INTO room_schedule(business_id,room_id,day_of_week,open_minute,close_minute) VALUES (?,?,?,?,?)", business, room, day, 0, 1440);
            jdbc.update("INSERT INTO tariff_rule(business_id,room_id,day_of_week,from_minute,to_minute,min_duration_minutes,price_per_hour) VALUES (?,?,?,?,?,?,?)",
                    business, room, day, 0, 1440, 0, new BigDecimal("100.00"));
        }
        OffsetDateTime from = OffsetDateTime.parse("2027-01-04T00:00:00+03:00");
        var body = new BookingController.ClientCreate(room, from, from.plusHours(48), "Client");

        var created = bookings.createClient(client, "test-" + business, "two-day-booking", body);

        assertEquals(new BigDecimal("4800.00"), created.totalPrice());
        assertEquals(96, created.breakdown().size());
        assertEquals(from.plusHours(48).toInstant(), created.endsAt().toInstant());
    }

    @Test
    void availabilityReturnsSlotsForConfiguredSchedule() {
        jdbc.update("INSERT INTO room_schedule(business_id,room_id,day_of_week,open_minute,close_minute) VALUES (?,?,?,?,?)",
                business, room, 1, 0, 1440);
        jdbc.update("INSERT INTO tariff_rule(business_id,room_id,day_of_week,from_minute,to_minute,min_duration_minutes,price_per_hour) VALUES (?,?,?,?,?,?,?)",
                business, room, 1, 0, 1440, 0, new BigDecimal("100.00"));

        var result = bookings.availability("test-" + business, room, LocalDate.parse("2027-01-04"));

        assertEquals(48, ((List<?>) result.get("free")).size());
    }

    private UUID insert(OffsetDateTime from, OffsetDateTime to, String status, UUID bid, UUID roomId, UUID clientId) {
        jdbc.update("INSERT INTO app_user(id,phone,name) VALUES (?,?,?) ON CONFLICT(id) DO NOTHING",
                clientId, "+1" + clientId.toString().replace("-", ""), "Client");
        return jdbc.queryForObject("INSERT INTO booking(business_id,room_id,client_id,starts_at,ends_at,status,total_price,price_breakdown) VALUES (?,?,?,?,?,?,?,?::jsonb) RETURNING id",
                UUID.class, bid, roomId, clientId, from, to, status, new BigDecimal("10.00"), "[]");
    }
}
