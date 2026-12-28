package ru.booking.booking;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Value;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import ru.booking.integration.IntegrationController;
import ru.booking.identity.JwtService;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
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
    @Autowired MockMvc mockMvc;
    @Autowired JwtService jwtService;
    @Value("${app.demo-webhook.secret}") String demoSecret;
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
        var body = new ClientCreate(room, from, from.plusHours(1), "Client");
        var created = bookings.createClient(client, slug, "request-1", body);
        var duplicate = bookings.createClient(client, slug, "request-1", body);
        assertEquals(created.id(), duplicate.id());

        var changedBody = new ClientCreate(room, from, from.plusHours(1), "Different name");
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
        var body = new ClientCreate(room, from, from.plusHours(48), "Client");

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

        var result = bookings.availability("test-" + business, room, LocalDate.parse("2027-01-04"), 30);

        assertEquals(48, ((List<?>) result.get("free")).size());
    }

    @Test
    void availabilityFiltersSlotsByRequestedDurationAndExistingBookings() {
        jdbc.update("INSERT INTO room_schedule(business_id,room_id,day_of_week,open_minute,close_minute) VALUES (?,?,?,?,?)",
                business, room, 1, 600, 720);
        jdbc.update("INSERT INTO tariff_rule(business_id,room_id,day_of_week,from_minute,to_minute,min_duration_minutes,price_per_hour) VALUES (?,?,?,?,?,?,?)",
                business, room, 1, 600, 720, 0, new BigDecimal("100.00"));
        insert(start, start.plusHours(1), "CONFIRMED", business, room, client);

        var oneHour = bookings.availability("test-" + business, room, LocalDate.parse("2027-01-04"), 60);
        var twoHours = bookings.availability("test-" + business, room, LocalDate.parse("2027-01-04"), 120);

        assertEquals(1, ((List<?>) oneHour.get("free")).size());
        assertEquals(0, ((List<?>) twoHours.get("free")).size());
    }

    @Test
    void availabilityRejectsDurationNotAlignedToRoomSlot() {
        var error = assertThrows(ResponseStatusException.class,
                () -> bookings.availability("test-" + business, room, LocalDate.parse("2027-01-04"), 45));

        assertEquals(422, error.getStatusCode().value());
    }

    @Test
    void availabilityHttpErrorHasUnprocessableStatusAndReadableDetail() throws Exception {
        mockMvc.perform(get("/api/v1/public/test-" + business + "/rooms/" + room + "/availability")
                        .param("date", "2027-01-04")
                        .param("durationMinutes", "45"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.status").value(422))
                .andExpect(jsonPath("$.detail").value("Длительность должна быть не меньше 30 минут и кратна шагу бронирования 30 минут."));
    }

    @Test
    void quoteHttpErrorExplainsClosedSchedule() throws Exception {
        var body = new SlotRequest(room, start, start.plusHours(1));

        mockMvc.perform(post("/api/v1/public/test-" + business + "/quote")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.status").value(422))
                .andExpect(jsonPath("$.detail").value("В выбранное время зал закрыт."));
    }

    @Test
    void quoteHttpErrorExplainsWhenDurationDoesNotFitSchedule() throws Exception {
        jdbc.update("INSERT INTO room_schedule(business_id,room_id,day_of_week,open_minute,close_minute) VALUES (?,?,?,?,?)",
                business, room, 1, 600, 660);
        var body = new SlotRequest(room, start, start.plusHours(2));

        mockMvc.perform(post("/api/v1/public/test-" + business + "/quote")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.status").value(422))
                .andExpect(jsonPath("$.detail").value("Выбранный интервал не помещается в расписание зала. Выберите другое время или меньшую длительность."));
    }

    @Test
    void bookingConflictHttpErrorExplainsThatSlotWasTaken() throws Exception {
        jdbc.update("INSERT INTO room_schedule(business_id,room_id,day_of_week,open_minute,close_minute) VALUES (?,?,?,?,?)",
                business, room, 1, 600, 660);
        jdbc.update("INSERT INTO tariff_rule(business_id,room_id,day_of_week,from_minute,to_minute,min_duration_minutes,price_per_hour) VALUES (?,?,?,?,?,?,?)",
                business, room, 1, 600, 660, 0, new BigDecimal("100.00"));
        insert(start, start.plusHours(1), "CONFIRMED", business, room, client);
        var body = new ClientCreate(room, start, start.plusHours(1), "Client");

        mockMvc.perform(post("/api/v1/public/test-" + business + "/bookings")
                        .header("Authorization", "Bearer " + jwtService.issue(client))
                        .header("Idempotency-Key", "overlap-test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Этот интервал уже занят. Обновите список свободного времени и выберите другой слот."));
    }

    @Test
    void scheduleUpdateRejectsExcludingActiveBookingAndLeavesScheduleUnchanged() throws Exception {
        jdbc.update("INSERT INTO business_member(business_id,user_id,role) VALUES (?,?,'OWNER')", business, client);
        jdbc.update("INSERT INTO room_schedule(business_id,room_id,day_of_week,open_minute,close_minute) VALUES (?,?,?,?,?)",
                business, room, 1, 600, 720);
        insert(start, start.plusHours(2), "CONFIRMED", business, room, client);

        mockMvc.perform(put("/api/v1/businesses/" + business + "/rooms/" + room + "/schedule")
                        .header("Authorization", "Bearer " + jwtService.issue(client))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"dayOfWeek\":1,\"openMinute\":720,\"closeMinute\":780}]"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Нельзя закрыть время действующей брони. Сначала отмените бронь клиента."));

        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM room_schedule WHERE business_id=? AND room_id=? "
                + "AND day_of_week=1 AND open_minute=600 AND close_minute=720", Integer.class, business, room));
    }

    @Test
    void scheduleUpdateAllowsClosingTimeOfFullyPastBooking() throws Exception {
        jdbc.update("INSERT INTO business_member(business_id,user_id,role) VALUES (?,?,'OWNER')", business, client);
        OffsetDateTime pastStart = OffsetDateTime.now(ZoneId.of("Europe/Moscow"))
                .minusDays(2).truncatedTo(ChronoUnit.HOURS);
        insert(pastStart, pastStart.plusHours(1), "CONFIRMED", business, room, client);

        mockMvc.perform(put("/api/v1/businesses/" + business + "/rooms/" + room + "/schedule")
                        .header("Authorization", "Bearer " + jwtService.issue(client))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM room_schedule WHERE business_id=? AND room_id=?",
                Integer.class, business, room));
    }

    @Test
    void scheduleUpdateIgnoresCancelledAndCompletedBookings() throws Exception {
        jdbc.update("INSERT INTO business_member(business_id,user_id,role) VALUES (?,?,'OWNER')", business, client);
        insert(start, start.plusHours(1), "CANCELLED", business, room, client);
        insert(start.plusHours(2), start.plusHours(3), "COMPLETED", business, room, client);

        mockMvc.perform(put("/api/v1/businesses/" + business + "/rooms/" + room + "/schedule")
                        .header("Authorization", "Bearer " + jwtService.issue(client))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void adminCanMoveBookingRecalculatePriceAndRejectStaleVersion() throws Exception {
        jdbc.update("INSERT INTO business_member(business_id,user_id,role) VALUES (?,?,'OWNER')", business, client);
        for (int day = 1; day <= 7; day++) {
            jdbc.update("INSERT INTO room_schedule(business_id,room_id,day_of_week,open_minute,close_minute) VALUES (?,?,?,?,?)",
                    business, room, day, 0, 1440);
            jdbc.update("INSERT INTO tariff_rule(business_id,room_id,day_of_week,from_minute,to_minute,min_duration_minutes,price_per_hour) VALUES (?,?,?,?,?,?,?)",
                    business, room, day, 0, 1440, 0, new BigDecimal("100.00"));
        }
        UUID bookingId = insert(start, start.plusHours(1), "CONFIRMED", business, room, client);
        String url = "/api/v1/businesses/" + business + "/bookings/" + bookingId;
        String auth = "Bearer " + jwtService.issue(client);

        mockMvc.perform(patch(url)
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new MoveRequest(room, start.plusHours(2), start.plusHours(4), 0))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.totalPrice").value(200.00));

        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM outbox_event WHERE business_id=? AND type='booking.updated'", Integer.class, business));

        mockMvc.perform(patch(url)
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new MoveRequest(room, start.plusHours(5), start.plusHours(6), 0))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Бронь была изменена другим запросом. Обновите список и попробуйте снова."));
    }

    @Test
    void adminCanCancelBookingReleaseTimeAndEmitOutboxEvent() throws Exception {
        jdbc.update("INSERT INTO business_member(business_id,user_id,role) VALUES (?,?,'OWNER')", business, client);
        jdbc.update("INSERT INTO room_schedule(business_id,room_id,day_of_week,open_minute,close_minute) VALUES (?,?,?,?,?)",
                business, room, 1, 600, 660);
        jdbc.update("INSERT INTO tariff_rule(business_id,room_id,day_of_week,from_minute,to_minute,min_duration_minutes,price_per_hour) VALUES (?,?,?,?,?,?,?)",
                business, room, 1, 600, 660, 0, new BigDecimal("100.00"));
        UUID bookingId = insert(start, start.plusHours(1), "CONFIRMED", business, room, client);

        mockMvc.perform(post("/api/v1/businesses/" + business + "/bookings/" + bookingId + "/cancel")
                        .header("Authorization", "Bearer " + jwtService.issue(client)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.version").value(1));

        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM outbox_event WHERE business_id=? AND type='booking.cancelled'", Integer.class, business));
        insert(start, start.plusHours(1), "CONFIRMED", business, room, UUID.randomUUID());
    }

    @Test
    void adminCancelRejectsRepeatedCancellationAndOtherBusinessBooking() throws Exception {
        jdbc.update("INSERT INTO business_member(business_id,user_id,role) VALUES (?,?,'OWNER')", business, client);
        UUID bookingId = insert(start, start.plusHours(1), "CONFIRMED", business, room, client);
        String url = "/api/v1/businesses/" + business + "/bookings/" + bookingId + "/cancel";

        mockMvc.perform(post(url).header("Authorization", "Bearer " + jwtService.issue(client)))
                .andExpect(status().isOk());
        mockMvc.perform(post(url).header("Authorization", "Bearer " + jwtService.issue(client)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Бронь уже отменена или завершена."));

        UUID outsider = UUID.randomUUID();
        mockMvc.perform(post(url).header("Authorization", "Bearer " + jwtService.issue(outsider)))
                .andExpect(status().isNotFound());

        UUID otherBusiness = UUID.randomUUID();
        jdbc.update("INSERT INTO business(id,name,slug,timezone) VALUES (?,?,?,?)", otherBusiness, "Other", "other-" + otherBusiness, "Europe/Moscow");
        UUID otherRoom = UUID.randomUUID();
        jdbc.update("INSERT INTO room(id,business_id,name,slot_minutes,min_duration_minutes) VALUES (?,?,?,?,?)", otherRoom, otherBusiness, "Other hall", 30, 30);
        UUID otherBooking = insert(start, start.plusHours(1), "CONFIRMED", otherBusiness, otherRoom, client);
        mockMvc.perform(post("/api/v1/businesses/" + business + "/bookings/" + otherBooking + "/cancel")
                        .header("Authorization", "Bearer " + jwtService.issue(client)))
                .andExpect(status().isNotFound());
    }

    @Test
    void allDaysTariffAppliesToEveryWeekdayAndSpecificDayOverridesIt() throws Exception {
        jdbc.update("INSERT INTO business_member(business_id,user_id,role) VALUES (?,?,'OWNER')", business, client);
        for (int day = 1; day <= 7; day++) {
            jdbc.update("INSERT INTO room_schedule(business_id,room_id,day_of_week,open_minute,close_minute) VALUES (?,?,?,?,?)",
                    business, room, day, 600, 660);
        }
        String url = "/api/v1/businesses/" + business + "/rooms/" + room + "/tariffs";
        String auth = "Bearer " + jwtService.issue(client);
        String allDays = "[{\"dayOfWeek\":0,\"fromMinute\":600,\"toMinute\":660,\"minDurationMinutes\":0,\"pricePerHour\":150.00}]";

        mockMvc.perform(put(url).header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON).content(allDays))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].dayOfWeek").value(0));

        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM tariff_rule WHERE business_id=? AND room_id=?",
                Integer.class, business, room));

        for (OffsetDateTime slot : List.of(start, start.plusDays(2))) {
            mockMvc.perform(post("/api/v1/public/test-" + business + "/quote")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(new SlotRequest(room, slot, slot.plusHours(1)))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(150.00));
        }

        String withOverride = "[{\"dayOfWeek\":0,\"fromMinute\":600,\"toMinute\":660,\"minDurationMinutes\":0,\"pricePerHour\":150.00},"
                + "{\"dayOfWeek\":1,\"fromMinute\":600,\"toMinute\":660,\"minDurationMinutes\":0,\"pricePerHour\":200.00}]";
        mockMvc.perform(put(url).header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON).content(withOverride))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/public/test-" + business + "/quote")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new SlotRequest(room, start, start.plusHours(1)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(200.00));
        mockMvc.perform(post("/api/v1/public/test-" + business + "/quote")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new SlotRequest(room, start.plusDays(2), start.plusDays(2).plusHours(1)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(150.00));
    }

    @Test
    void demoProfileAutoConfiguresWebhookForNewBusiness() throws Exception {
        String slug = "demo-" + UUID.randomUUID();
        mockMvc.perform(post("/api/v1/businesses")
                        .header("Authorization", "Bearer " + jwtService.issue(client))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new ru.booking.tenant.BusinessCreate(
                                "Demo", slug, "Europe/Moscow"))))
                .andExpect(status().isCreated());

        String url = jdbc.queryForObject("SELECT url FROM webhook_endpoint WHERE business_id=(SELECT id FROM business WHERE slug=?)",
                String.class, slug);
        assertEquals("http://localhost:8080/mock-crm/events", url);
    }

    @Test
    void mockCrmReceiverChecksSignatureAndTimestamp() throws Exception {
        String body = "{\"eventId\":\"demo-event\",\"type\":\"booking.created\"}";
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String signature = new String(IntegrationController.hmac(demoSecret, timestamp + "." + body), StandardCharsets.UTF_8);

        mockMvc.perform(post("/mock-crm/events")
                        .header("X-Timestamp", timestamp).header("X-Signature", signature)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());

        mockMvc.perform(post("/mock-crm/events")
                        .header("X-Timestamp", timestamp).header("X-Signature", "bad-signature")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/mock-crm/events")
                        .header("X-Timestamp", "1").header("X-Signature", signature)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void protectedEndpointReturnsReadableUnauthorizedProblem() throws Exception {
        mockMvc.perform(get("/api/v1/businesses/" + business + "/rooms"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.detail").value("Для этого действия необходимо войти в аккаунт."));
    }

    @Test
    void protectedEndpointRejectsInvalidTokenWithReadableUnauthorizedProblem() throws Exception {
        mockMvc.perform(get("/api/v1/businesses/" + business + "/rooms")
                        .header("Authorization", "Bearer invalid-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.detail").value("Сессия истекла или токен недействителен. Войдите в аккаунт повторно."));
    }

    private UUID insert(OffsetDateTime from, OffsetDateTime to, String status, UUID bid, UUID roomId, UUID clientId) {
        jdbc.update("INSERT INTO app_user(id,phone,name) VALUES (?,?,?) ON CONFLICT(id) DO NOTHING",
                clientId, "+1" + clientId.toString().replace("-", ""), "Client");
        return jdbc.queryForObject("INSERT INTO booking(business_id,room_id,client_id,starts_at,ends_at,status,total_price,price_breakdown) VALUES (?,?,?,?,?,?,?,?::jsonb) RETURNING id",
                UUID.class, bid, roomId, clientId, from, to, status, new BigDecimal("10.00"), "[]");
    }
}
