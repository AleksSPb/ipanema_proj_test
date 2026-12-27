package ru.booking.booking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import ru.booking.pricing.BookingRules;
import ru.booking.pricing.PricingService;
import ru.booking.pricing.Quote;
import ru.booking.pricing.ScheduleInterval;
import ru.booking.pricing.TariffRule;
import ru.booking.tenant.BusinessController;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class BookingController {
    private static final Logger log = LoggerFactory.getLogger(BookingController.class);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final PricingService pricing = new PricingService();

    public BookingController(JdbcTemplate jdbc, ObjectMapper json) { this.jdbc = jdbc; this.json = json; }

    @GetMapping("/businesses/{bid}/bookings")
    public List<BookingDto> listAdmin(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid,
                                      @RequestParam OffsetDateTime from, @RequestParam OffsetDateTime to) {
        member(bid, userId); validRange(from, to);
        return jdbc.query("SELECT b.id FROM booking b WHERE b.business_id=? AND b.starts_at < ? AND b.ends_at > ? ORDER BY b.starts_at",
                (rs, row) -> getBooking(bid, rs.getObject(1, UUID.class)), bid, to, from);
    }

    @PostMapping("/businesses/{bid}/bookings")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public BookingDto createAdmin(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid, @RequestBody AdminCreate body) {
        member(bid, userId);
        if (body.phone() == null || !body.phone().matches("\\+[0-9]{10,15}") || body.name() == null || body.name().isBlank())
            throw bad("Client name and international phone are required");
        UUID client = jdbc.queryForObject("INSERT INTO app_user(phone,name) VALUES (?,?) ON CONFLICT(phone) DO UPDATE SET name=excluded.name RETURNING id",
                UUID.class, body.phone(), body.name().trim());
        return create(bid, client, body.name().trim(), body.roomId(), body.startsAt(), body.endsAt(), null, null);
    }

    @PatchMapping("/businesses/{bid}/bookings/{id}")
    @Transactional
    public BookingDto move(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid, @PathVariable UUID id, @RequestBody MoveRequest body) {
        member(bid, userId);
        BookingDto current = getBooking(bid, id);
        if (current.status().equals("CANCELLED")) throw conflict("Отменённую бронь нельзя перенести.");
        if (current.version() != body.version()) throw conflict("Бронь была изменена другим запросом. Обновите список и попробуйте снова.");
        PriceAndSchedule checked = validateAndQuote(bid, body.roomId(), body.startsAt(), body.endsAt());
        String price = writeJson(checked.quote().breakdown());
        try {
            int changed = jdbc.update("UPDATE booking SET room_id=?,starts_at=?,ends_at=?,total_price=?,price_breakdown=?::jsonb,version=version+1 WHERE business_id=? AND id=? AND version=? AND status='CONFIRMED'",
                    body.roomId(), body.startsAt(), body.endsAt(), checked.quote().total(), price, bid, id, body.version());
            if (changed == 0) throw conflict("Бронь была изменена другим запросом. Обновите список и попробуйте снова.");
        } catch (DataIntegrityViolationException e) { throw conflict("Этот интервал уже занят. Выберите другое время."); }
        BookingDto moved = getBooking(bid, id);
        enqueue(bid, "booking.updated", moved);
        log.info("booking.updated business={} booking={} room={} {}..{} price={} version={}",
                bid, id, moved.roomId(), moved.startsAt(), moved.endsAt(), moved.totalPrice(), moved.version());
        return moved;
    }

    @PostMapping("/businesses/{bid}/bookings/{id}/cancel")
    @Transactional
    public BookingDto cancelAdmin(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid, @PathVariable UUID id) {
        member(bid, userId);
        getBooking(bid, id);
        return cancel(bid, id, null);
    }

    @GetMapping("/public/{slug}/rooms")
    public Map<String, Object> publicRooms(@PathVariable String slug) {
        BusinessDto business = business(slug);
        List<RoomMini> rooms = jdbc.query("SELECT id,name,slot_minutes,min_duration_minutes,active FROM room WHERE business_id=? AND active=true ORDER BY name",
                (rs, row) -> new RoomMini(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("slot_minutes"), rs.getInt("min_duration_minutes"), rs.getBoolean("active")), business.id());
        return Map.of("business", Map.of("name", business.name(), "timezone", business.timezone()), "rooms", rooms);
    }

    @GetMapping("/public/{slug}/rooms/{id}/availability")
    public Map<String, Object> availability(@PathVariable String slug, @PathVariable UUID id, @RequestParam LocalDate date,
                                           @RequestParam(required = false) Integer durationMinutes) {
        BusinessDto business = business(slug); RoomConfig room = room(business.id(), id);
        int requestedDuration = durationMinutes == null ? room.minDurationMinutes() : durationMinutes;
        if (requestedDuration < room.minDurationMinutes() || requestedDuration % room.slotMinutes() != 0) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Длительность должна быть не меньше " + room.minDurationMinutes()
                            + " минут и кратна шагу бронирования " + room.slotMinutes() + " минут.");
        }
        ZoneId zone = ZoneId.of(business.timezone());
        List<ScheduleInterval> intervals = schedule(business.id(), id);
        List<Map<String, Object>> free = new ArrayList<>();
        for (ScheduleInterval interval : intervals) {
            if (interval.dayOfWeek() != date.getDayOfWeek().getValue()) continue;
            for (int minute = interval.openMinute(); minute < interval.closeMinute(); minute += room.slotMinutes()) {
                ZonedDateTime start = date.atStartOfDay(zone).plusMinutes(minute);
                ZonedDateTime end = start.plusMinutes(requestedDuration);
                if (!start.isAfter(ZonedDateTime.now(zone))) continue;
                try { validateAndQuote(business.id(), id, start.toOffsetDateTime(), end.toOffsetDateTime()); }
                catch (ResponseStatusException e) { continue; }
                Integer occupied = jdbc.queryForObject("SELECT count(*) FROM booking WHERE room_id=? AND status='CONFIRMED' AND starts_at < ? AND ends_at > ?",
                        Integer.class, id, end.toOffsetDateTime(), start.toOffsetDateTime());
                if (occupied == null || occupied == 0) free.add(Map.of("startsAt", start, "endsAt", end));
            }
        }
        return Map.of("date", date, "free", free);
    }

    @PostMapping("/public/{slug}/quote")
    public Quote quotePublic(@PathVariable String slug, @RequestBody SlotRequest request) {
        BusinessDto business = business(slug);
        return validateAndQuote(business.id(), request.roomId(), request.startsAt(), request.endsAt()).quote();
    }

    @PostMapping("/public/{slug}/bookings")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public BookingDto createClient(@AuthenticationPrincipal UUID userId, @PathVariable String slug,
                                   @RequestHeader("Idempotency-Key") String key, @RequestBody ClientCreate body) {
        BusinessDto business = business(slug);
        if (key == null || key.isBlank() || key.length() > 200) throw bad("Idempotency-Key is required");
        if (body.name() != null && !body.name().isBlank()) jdbc.update("UPDATE app_user SET name=? WHERE id=?", body.name().trim(), userId);
        String fingerprint = fingerprint(userId, body);
        UUID previousId = jdbc.query("SELECT id FROM booking WHERE business_id=? AND idempotency_key=?",
                rs -> rs.next() ? rs.getObject(1, UUID.class) : null, business.id(), key);
        if (previousId != null) return sameIdempotentRequest(business.id(), previousId, userId, body, fingerprint);
        try { return create(business.id(), userId, body.name(), body.roomId(), body.startsAt(), body.endsAt(), key, fingerprint); }
        catch (DuplicateKeyForIdempotency e) {
            BookingDto old = jdbc.queryForObject("SELECT id FROM booking WHERE business_id=? AND idempotency_key=?", (rs, row) -> getBooking(business.id(), rs.getObject(1, UUID.class)), business.id(), key);
            return sameIdempotentRequest(business.id(), old.id(), userId, body, fingerprint);
        }
    }

    @GetMapping("/me/bookings")
    public List<Map<String, Object>> myBookings(@AuthenticationPrincipal UUID userId) {
        return jdbc.query("SELECT b.id,b.business_id,b.starts_at FROM booking b WHERE b.client_id=? ORDER BY b.starts_at DESC", (rs, row) -> {
            BookingDto booking = getBooking(rs.getObject("business_id", UUID.class), rs.getObject("id", UUID.class));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", booking.id()); result.put("roomId", booking.roomId()); result.put("roomName", booking.roomName());
            result.put("startsAt", booking.startsAt()); result.put("endsAt", booking.endsAt()); result.put("status", booking.status());
            result.put("totalPrice", booking.totalPrice()); result.put("version", booking.version()); result.put("client", booking.client());
            result.put("breakdown", booking.breakdown()); result.put("businessName", businessName(rs.getObject("business_id", UUID.class)));
            return result;
        }, userId);
    }

    @PostMapping("/me/bookings/{id}/cancel")
    @Transactional
    public BookingDto cancelMine(@AuthenticationPrincipal UUID userId, @PathVariable UUID id) {
        UUID bid = jdbc.query("SELECT business_id FROM booking WHERE id=? AND client_id=?", rs -> rs.next() ? rs.getObject(1, UUID.class) : null, id, userId);
        if (bid == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found");
        return cancel(bid, id, userId);
    }

    private BookingDto create(UUID bid, UUID clientId, String name, UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt, String key, String fingerprint) {
        try {
            PriceAndSchedule data = validateAndQuote(bid, roomId, startsAt, endsAt);
            UUID id = jdbc.query("INSERT INTO booking(business_id,room_id,client_id,starts_at,ends_at,status,total_price,price_breakdown,idempotency_key,idempotency_fingerprint) VALUES (?,?,?,?,?,'CONFIRMED',?,?::jsonb,?,?) ON CONFLICT (business_id,idempotency_key) DO NOTHING RETURNING id",
                    rs -> rs.next() ? rs.getObject(1, UUID.class) : null, bid, roomId, clientId, startsAt, endsAt, data.quote().total(), writeJson(data.quote().breakdown()), key, fingerprint);
            if (id == null) throw new DuplicateKeyForIdempotency();
            BookingDto created = getBooking(bid, id);
            enqueue(bid, "booking.created", created);
            log.info("booking.created business={} booking={} room={} {}..{} price={}",
                    bid, id, created.roomId(), created.startsAt(), created.endsAt(), created.totalPrice());
            return created;
        } catch (DataIntegrityViolationException e) {
            throw conflict("Этот интервал уже занят. Обновите список свободного времени и выберите другой слот.");
        }
    }

    private BookingDto sameIdempotentRequest(UUID bid, UUID bookingId, UUID userId, ClientCreate body, String fingerprint) {
        BookingDto old = getBooking(bid, bookingId);
        String stored = jdbc.queryForObject("SELECT idempotency_fingerprint FROM booking WHERE business_id=? AND id=?", String.class, bid, bookingId);
        if (!old.client().id().equals(userId) || !java.util.Objects.equals(stored, fingerprint) || !old.roomId().equals(body.roomId())
                || !old.startsAt().toInstant().equals(body.startsAt().toInstant())
                || !old.endsAt().toInstant().equals(body.endsAt().toInstant()))
            throw conflict("Idempotency key was already used with a different request");
        return old;
    }

    private String fingerprint(UUID userId, ClientCreate body) {
        try {
            String content = json.writeValueAsString(Map.of("clientId", userId, "roomId", body.roomId(),
                    "startsAt", body.startsAt().toString(), "endsAt", body.endsAt().toString(), "name", body.name() == null ? "" : body.name()));
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception ex) { throw new IllegalStateException("Could not fingerprint booking request", ex); }
    }

    private BookingDto cancel(UUID bid, UUID id, UUID owner) {
        String sql = "UPDATE booking SET status='CANCELLED',version=version+1 WHERE business_id=? AND id=? AND status='CONFIRMED'" + (owner == null ? "" : " AND client_id=?");
        int changed = owner == null ? jdbc.update(sql, bid, id) : jdbc.update(sql, bid, id, owner);
        if (changed == 0) throw conflict("Бронь уже отменена или завершена.");
        BookingDto cancelled = getBooking(bid, id);
        enqueue(bid, "booking.cancelled", cancelled);
        log.info("booking.cancelled business={} booking={} by={}", bid, id, owner == null ? "admin" : "client");
        return cancelled;
    }

    private void enqueue(UUID bid, String type, BookingDto booking) {
        Integer configured = jdbc.queryForObject("SELECT count(*) FROM webhook_endpoint WHERE business_id=?", Integer.class, bid);
        if (configured == null || configured == 0) {
            log.debug("outbox.skipped business={} type={} (webhook not configured)", bid, type);
            return;
        }
        Map<String, Object> payload = Map.of(
                "eventId", UUID.randomUUID(), "type", type, "occurredAt", OffsetDateTime.now(),
                "booking", Map.of("id", booking.id(), "version", booking.version(), "roomId", booking.roomId(),
                        "status", booking.status(), "startsAt", booking.startsAt(), "endsAt", booking.endsAt(), "totalPrice", booking.totalPrice()));
        jdbc.update("INSERT INTO outbox_event(business_id,type,payload) VALUES (?,?,?::jsonb)", bid, type, writeJson(payload));
        log.info("outbox.enqueued business={} type={} booking={}", bid, type, booking.id());
    }

    private PriceAndSchedule validateAndQuote(UUID bid, UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt) {
        if (startsAt == null || endsAt == null) throw bad("Booking times are required");
        RoomConfig room = room(bid, roomId);
        String timezone = jdbc.queryForObject("SELECT timezone FROM business WHERE id=?", String.class, bid);
        ZoneId zone = ZoneId.of(timezone);
        try { BookingRules.validate(startsAt.toZonedDateTime(), endsAt.toZonedDateTime(), ZonedDateTime.now(zone), zone,
                room.slotMinutes(), room.minDurationMinutes(), schedule(bid, roomId)); }
        catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage()); }
        return new PriceAndSchedule(quote(bid, roomId, startsAt, endsAt));
    }

    private Quote quote(UUID bid, UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt) {
        RoomConfig room = room(bid, roomId);
        List<TariffRule> tariffs = jdbc.query("SELECT day_of_week,from_minute,to_minute,min_duration_minutes,price_per_hour FROM tariff_rule WHERE business_id=? AND room_id=?",
                (rs, row) -> new TariffRule(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getBigDecimal(5)), bid, roomId);
        String timezone = jdbc.queryForObject("SELECT timezone FROM business WHERE id=?", String.class, bid);
        try { return pricing.quote(startsAt.atZoneSameInstant(ZoneId.of(timezone)), endsAt.atZoneSameInstant(ZoneId.of(timezone)), room.slotMinutes(), tariffs); }
        catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage()); }
    }

    private List<ScheduleInterval> schedule(UUID bid, UUID roomId) {
        return jdbc.query("SELECT day_of_week,open_minute,close_minute FROM room_schedule WHERE business_id=? AND room_id=? ORDER BY day_of_week,open_minute",
                (rs, row) -> new ScheduleInterval(rs.getInt(1), rs.getInt(2), rs.getInt(3)), bid, roomId);
    }
    private RoomConfig room(UUID bid, UUID id) {
        RoomConfig r = jdbc.query("SELECT id,slot_minutes,min_duration_minutes,active FROM room WHERE business_id=? AND id=?",
                rs -> rs.next() ? new RoomConfig(rs.getObject(1, UUID.class), rs.getInt(2), rs.getInt(3), rs.getBoolean(4)) : null, bid, id);
        if (r == null || !r.active()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Active room not found");
        return r;
    }
    private BusinessDto business(String slug) {
        BusinessDto b = jdbc.query("SELECT id,name,slug,timezone FROM business WHERE slug=?", rs -> rs.next() ? new BusinessDto(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)) : null, slug);
        if (b == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        return b;
    }
    private String businessName(UUID id) { return jdbc.queryForObject("SELECT name FROM business WHERE id=?", String.class, id); }
    private BookingDto getBooking(UUID bid, UUID id) {
        return jdbc.query("SELECT b.id,b.room_id,r.name,b.starts_at,b.ends_at,b.status,b.total_price,b.version,u.id client_id,u.name client_name,u.phone,b.price_breakdown FROM booking b JOIN room r ON r.id=b.room_id JOIN app_user u ON u.id=b.client_id WHERE b.business_id=? AND b.id=?",
                rs -> {
                    if (!rs.next()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found");
                    List<?> breakdown;
                    try { breakdown = json.readValue(rs.getString("price_breakdown"), List.class); } catch (Exception e) { breakdown = List.of(); }
                    return new BookingDto(rs.getObject("id", UUID.class), rs.getObject("room_id", UUID.class), rs.getString("name"), rs.getObject("starts_at", OffsetDateTime.class), rs.getObject("ends_at", OffsetDateTime.class), rs.getString("status"), rs.getBigDecimal("total_price"), rs.getInt("version"), new ClientDto(rs.getObject("client_id", UUID.class), rs.getString("client_name"), rs.getString("phone")), breakdown);
                }, bid, id);
    }
    private void member(UUID bid, UUID user) { BusinessController.requireMember(jdbc, bid, user); }
    private static void validRange(OffsetDateTime from, OffsetDateTime to) { if (from == null || to == null || !from.isBefore(to)) throw bad("Invalid date range"); }
    private static ResponseStatusException bad(String text) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, text); }
    private static ResponseStatusException conflict(String text) { return new ResponseStatusException(HttpStatus.CONFLICT, text); }
    private String writeJson(Object value) { try { return json.writeValueAsString(value); } catch (Exception e) { throw new IllegalStateException("Could not serialize booking price", e); } }

    public record AdminCreate(UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt, String phone, String name) {}
    public record SlotRequest(UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt) {}
    public record ClientCreate(UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt, String name) {}
    public record MoveRequest(UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt, int version) {}
    public record RoomMini(UUID id, String name, int slotMinutes, int minDurationMinutes, boolean active) {}
    public record ClientDto(UUID id, String name, String phone) {}
    public record BookingDto(UUID id, UUID roomId, String roomName, OffsetDateTime startsAt, OffsetDateTime endsAt,
                             String status, java.math.BigDecimal totalPrice, int version, ClientDto client, List<?> breakdown) {}
    private record RoomConfig(UUID id, int slotMinutes, int minDurationMinutes, boolean active) {}
    private record PriceAndSchedule(Quote quote) {}
    private static final class DuplicateKeyForIdempotency extends RuntimeException {}
    private record BusinessDto(UUID id, String name, String slug, String timezone) {}
}
