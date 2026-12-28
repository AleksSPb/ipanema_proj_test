package ru.booking.booking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.booking.common.ApiErrors;
import ru.booking.identity.UserRepository;
import ru.booking.pricing.BookingRules;
import ru.booking.pricing.PricingService;
import ru.booking.pricing.Quote;
import ru.booking.pricing.ScheduleInterval;
import ru.booking.pricing.TariffRule;
import ru.booking.resource.Room;
import ru.booking.resource.RoomService;
import ru.booking.tenant.Business;
import ru.booking.tenant.BusinessService;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
public class BookingService {
    private static final Logger log = LoggerFactory.getLogger(BookingService.class);
    private final BookingRepository bookings;
    private final RoomService rooms;
    private final BusinessService businesses;
    private final UserRepository users;
    private final ObjectMapper json;
    private final PricingService pricing = new PricingService();

    public BookingService(BookingRepository bookings, RoomService rooms, BusinessService businesses,
                          UserRepository users, ObjectMapper json) {
        this.bookings = bookings; this.rooms = rooms; this.businesses = businesses; this.users = users; this.json = json;
    }

    public List<BookingDto> listAdmin(UUID userId, UUID bid, OffsetDateTime from, OffsetDateTime to) {
        businesses.requireMember(bid, userId);
        validRange(from, to);
        return bookings.findIdsByBusinessAndRange(bid, from, to).stream().map(id -> BookingDto.from(getBooking(bid, id))).toList();
    }

    @Transactional
    public BookingDto createAdmin(UUID userId, UUID bid, AdminCreate body) {
        businesses.requireMember(bid, userId);
        if (body.phone() == null || !body.phone().matches("\\+[0-9]{10,15}") || body.name() == null || body.name().isBlank()) {
            throw ApiErrors.bad("Client name and international phone are required");
        }
        UUID client = users.upsertByPhone(body.phone());
        users.updateName(client, body.name().trim());
        return BookingDto.from(create(bid, client, body.name().trim(), body.roomId(), body.startsAt(), body.endsAt(), null, null));
    }

    @Transactional
    public BookingDto move(UUID userId, UUID bid, UUID id, MoveRequest body) {
        businesses.requireMember(bid, userId);
        Booking current = getBooking(bid, id);
        if ("CANCELLED".equals(current.status())) throw ApiErrors.conflict("Отменённую бронь нельзя перенести.");
        if (current.version() != body.version()) {
            throw ApiErrors.conflict("Бронь была изменена другим запросом. Обновите список и попробуйте снова.");
        }
        PriceAndSchedule checked = validateAndQuote(bid, body.roomId(), body.startsAt(), body.endsAt());
        try {
            int changed = bookings.updateMove(bid, id, body.roomId(), body.startsAt(), body.endsAt(),
                    checked.quote().total(), writeJson(checked.quote().breakdown()), body.version());
            if (changed == 0) {
                throw ApiErrors.conflict("Бронь была изменена другим запросом. Обновите список и попробуйте снова.");
            }
        } catch (DataIntegrityViolationException e) {
            throw ApiErrors.conflict("Этот интервал уже занят. Выберите другое время.");
        }
        Booking moved = getBooking(bid, id);
        enqueue(bid, "booking.updated", moved);
        log.info("booking.updated business={} booking={} room={} {}..{} price={} version={}",
                bid, id, moved.roomId(), moved.startsAt(), moved.endsAt(), moved.totalPrice(), moved.version());
        return BookingDto.from(moved);
    }

    @Transactional
    public BookingDto cancelAdmin(UUID userId, UUID bid, UUID id) {
        businesses.requireMember(bid, userId);
        getBooking(bid, id);
        return BookingDto.from(cancel(bid, id, null));
    }

    public Map<String, Object> publicRooms(String slug) {
        Business business = businesses.bySlug(slug);
        List<RoomMini> roomDtos = rooms.activeRooms(business.id()).stream()
                .map(r -> new RoomMini(r.id(), r.name(), r.slotMinutes(), r.minDurationMinutes(), r.active())).toList();
        return Map.of("business", Map.of("name", business.name(), "timezone", business.timezone()), "rooms", roomDtos);
    }

    public Map<String, Object> availability(String slug, UUID roomId, LocalDate date, Integer durationMinutes) {
        Business business = businesses.bySlug(slug);
        Room room = rooms.requireActiveConfig(business.id(), roomId);
        int requestedDuration = durationMinutes == null ? room.minDurationMinutes() : durationMinutes;
        if (requestedDuration < room.minDurationMinutes() || requestedDuration % room.slotMinutes() != 0) {
            throw ApiErrors.unprocessable("Длительность должна быть не меньше " + room.minDurationMinutes()
                    + " минут и кратна шагу бронирования " + room.slotMinutes() + " минут.");
        }
        ZoneId zone = ZoneId.of(business.timezone());
        List<ScheduleInterval> intervals = rooms.findSchedule(business.id(), roomId);
        List<Map<String, Object>> free = new ArrayList<>();
        for (ScheduleInterval interval : intervals) {
            if (interval.dayOfWeek() != date.getDayOfWeek().getValue()) continue;
            for (int minute = interval.openMinute(); minute < interval.closeMinute(); minute += room.slotMinutes()) {
                ZonedDateTime start = date.atStartOfDay(zone).plusMinutes(minute);
                ZonedDateTime end = start.plusMinutes(requestedDuration);
                if (!start.isAfter(ZonedDateTime.now(zone))) continue;
                try { validateAndQuote(business.id(), roomId, start.toOffsetDateTime(), end.toOffsetDateTime()); }
                catch (org.springframework.web.server.ResponseStatusException e) { continue; }
                if (bookings.countOverlapping(roomId, start.toOffsetDateTime(), end.toOffsetDateTime()) == 0) {
                    free.add(Map.of("startsAt", start, "endsAt", end));
                }
            }
        }
        return Map.of("date", date, "free", free);
    }

    public Quote quotePublic(String slug, SlotRequest request) {
        Business business = businesses.bySlug(slug);
        return validateAndQuote(business.id(), request.roomId(), request.startsAt(), request.endsAt()).quote();
    }

    @Transactional
    public BookingDto createClient(UUID userId, String slug, String key, ClientCreate body) {
        Business business = businesses.bySlug(slug);
        if (key == null || key.isBlank() || key.length() > 200) throw ApiErrors.bad("Idempotency-Key is required");
        if (body.name() != null && !body.name().isBlank()) users.updateName(userId, body.name().trim());
        String fingerprint = fingerprint(userId, body);
        UUID previousId = bookings.findIdByIdempotencyKey(business.id(), key).orElse(null);
        if (previousId != null) return BookingDto.from(sameIdempotentRequest(business.id(), previousId, userId, body, fingerprint));
        try {
            return BookingDto.from(create(business.id(), userId, body.name(), body.roomId(), body.startsAt(), body.endsAt(), key, fingerprint));
        } catch (DuplicateKeyForIdempotency e) {
            UUID old = bookings.findIdByIdempotencyKey(business.id(), key)
                    .orElseThrow(() -> ApiErrors.conflict("Idempotency key was already used with a different request"));
            return BookingDto.from(sameIdempotentRequest(business.id(), old, userId, body, fingerprint));
        }
    }

    public List<Map<String, Object>> myBookings(UUID userId) {
        return bookings.findRefsByClient(userId).stream().map(ref -> {
            Booking booking = getBooking(ref.businessId(), ref.id());
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", booking.id()); result.put("roomId", booking.roomId()); result.put("roomName", booking.roomName());
            result.put("startsAt", booking.startsAt()); result.put("endsAt", booking.endsAt()); result.put("status", booking.status());
            result.put("totalPrice", booking.totalPrice()); result.put("version", booking.version()); result.put("client", booking.client());
            result.put("breakdown", booking.breakdown()); result.put("businessName", businesses.nameById(ref.businessId()));
            return result;
        }).toList();
    }

    @Transactional
    public BookingDto cancelMine(UUID userId, UUID id) {
        UUID bid = bookings.findBusinessIdByIdAndClient(id, userId).orElseThrow(() -> ApiErrors.notFound("Booking not found"));
        return BookingDto.from(cancel(bid, id, userId));
    }

    private Booking create(UUID bid, UUID clientId, String name, UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt,
                           String key, String fingerprint) {
        try {
            PriceAndSchedule data = validateAndQuote(bid, roomId, startsAt, endsAt);
            UUID id = bookings.insert(bid, roomId, clientId, startsAt, endsAt, data.quote().total(),
                    writeJson(data.quote().breakdown()), key, fingerprint).orElseThrow(DuplicateKeyForIdempotency::new);
            Booking created = getBooking(bid, id);
            enqueue(bid, "booking.created", created);
            log.info("booking.created business={} booking={} room={} {}..{} price={}",
                    bid, id, created.roomId(), created.startsAt(), created.endsAt(), created.totalPrice());
            return created;
        } catch (DataIntegrityViolationException e) {
            throw ApiErrors.conflict("Этот интервал уже занят. Обновите список свободного времени и выберите другой слот.");
        }
    }

    private Booking sameIdempotentRequest(UUID bid, UUID bookingId, UUID userId, ClientCreate body, String fingerprint) {
        Booking old = getBooking(bid, bookingId);
        String stored = bookings.findIdempotencyFingerprint(bid, bookingId).orElse(null);
        if (!old.client().id().equals(userId) || !Objects.equals(stored, fingerprint) || !old.roomId().equals(body.roomId())
                || !old.startsAt().toInstant().equals(body.startsAt().toInstant())
                || !old.endsAt().toInstant().equals(body.endsAt().toInstant())) {
            throw ApiErrors.conflict("Idempotency key was already used with a different request");
        }
        return old;
    }

    private String fingerprint(UUID userId, ClientCreate body) {
        try {
            String content = json.writeValueAsString(Map.of("clientId", userId, "roomId", body.roomId(),
                    "startsAt", body.startsAt().toString(), "endsAt", body.endsAt().toString(),
                    "name", body.name() == null ? "" : body.name()));
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("Could not fingerprint booking request", ex);
        }
    }

    private Booking cancel(UUID bid, UUID id, UUID ownerClientId) {
        int changed = bookings.cancel(bid, id, ownerClientId);
        if (changed == 0) throw ApiErrors.conflict("Бронь уже отменена или завершена.");
        Booking cancelled = getBooking(bid, id);
        enqueue(bid, "booking.cancelled", cancelled);
        log.info("booking.cancelled business={} booking={} by={}", bid, id, ownerClientId == null ? "admin" : "client");
        return cancelled;
    }

    private void enqueue(UUID bid, String type, Booking booking) {
        if (!bookings.hasWebhookEndpoint(bid)) {
            log.debug("outbox.skipped business={} type={} (webhook not configured)", bid, type);
            return;
        }
        Map<String, Object> payload = Map.of(
                "eventId", UUID.randomUUID(), "type", type, "occurredAt", OffsetDateTime.now(),
                "booking", Map.of("id", booking.id(), "version", booking.version(), "roomId", booking.roomId(),
                        "status", booking.status(), "startsAt", booking.startsAt(), "endsAt", booking.endsAt(),
                        "totalPrice", booking.totalPrice()));
        bookings.insertOutboxEvent(bid, type, writeJson(payload));
        log.info("outbox.enqueued business={} type={} booking={}", bid, type, booking.id());
    }

    private PriceAndSchedule validateAndQuote(UUID bid, UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt) {
        if (startsAt == null || endsAt == null) throw ApiErrors.bad("Booking times are required");
        Room room = rooms.requireActiveConfig(bid, roomId);
        String timezone = businesses.timezoneById(bid);
        ZoneId zone = ZoneId.of(timezone);
        List<ScheduleInterval> schedule = rooms.findSchedule(bid, roomId);
        try {
            BookingRules.validate(startsAt.toZonedDateTime(), endsAt.toZonedDateTime(), ZonedDateTime.now(zone),
                    zone, room.slotMinutes(), room.minDurationMinutes(), schedule);
        } catch (IllegalArgumentException e) {
            throw ApiErrors.unprocessable(e.getMessage());
        }
        return new PriceAndSchedule(quote(bid, room, roomId, startsAt, endsAt));
    }

    private Quote quote(UUID bid, Room room, UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt) {
        List<TariffRule> tariffs = rooms.findTariffs(bid, roomId);
        String timezone = businesses.timezoneById(bid);
        try {
            return pricing.quote(startsAt.atZoneSameInstant(ZoneId.of(timezone)), endsAt.atZoneSameInstant(ZoneId.of(timezone)),
                    room.slotMinutes(), tariffs);
        } catch (IllegalArgumentException e) {
            throw ApiErrors.unprocessable(e.getMessage());
        }
    }

    private Booking getBooking(UUID bid, UUID id) {
        return bookings.findById(bid, id).orElseThrow(() -> ApiErrors.notFound("Booking not found"));
    }

    private static void validRange(OffsetDateTime from, OffsetDateTime to) {
        if (from == null || to == null || !from.isBefore(to)) throw ApiErrors.bad("Invalid date range");
    }

    private String writeJson(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalStateException("Could not serialize booking price", e); }
    }

    private record PriceAndSchedule(Quote quote) {}
    private static final class DuplicateKeyForIdempotency extends RuntimeException {}
}
