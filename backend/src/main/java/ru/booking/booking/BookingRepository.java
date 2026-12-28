package ru.booking.booking;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class BookingRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public BookingRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public List<UUID> findIdsByBusinessAndRange(UUID businessId, OffsetDateTime from, OffsetDateTime to) {
        return jdbc.query("SELECT b.id FROM booking b WHERE b.business_id=? AND b.starts_at < ? AND b.ends_at > ? ORDER BY b.starts_at",
                (rs, row) -> rs.getObject(1, UUID.class), businessId, to, from);
    }

    public List<BookingRef> findRefsByClient(UUID userId) {
        return jdbc.query("SELECT id, business_id FROM booking WHERE client_id=? ORDER BY starts_at DESC",
                (rs, row) -> new BookingRef(rs.getObject("id", UUID.class), rs.getObject("business_id", UUID.class)), userId);
    }

    public Optional<UUID> findIdByIdempotencyKey(UUID businessId, String key) {
        return jdbc.query("SELECT id FROM booking WHERE business_id=? AND idempotency_key=?",
                rs -> rs.next() ? Optional.of(rs.getObject(1, UUID.class)) : Optional.empty(), businessId, key);
    }

    public Optional<UUID> findBusinessIdByIdAndClient(UUID id, UUID clientId) {
        return jdbc.query("SELECT business_id FROM booking WHERE id=? AND client_id=?",
                rs -> rs.next() ? Optional.of(rs.getObject(1, UUID.class)) : Optional.empty(), id, clientId);
    }

    public Optional<UUID> insert(UUID businessId, UUID roomId, UUID clientId, OffsetDateTime startsAt, OffsetDateTime endsAt,
                                 BigDecimal totalPrice, String priceBreakdownJson, String idempotencyKey, String fingerprint) {
        return jdbc.query("INSERT INTO booking(business_id,room_id,client_id,starts_at,ends_at,status,total_price,price_breakdown,idempotency_key,idempotency_fingerprint) "
                        + "VALUES (?,?,?,?,?,'CONFIRMED',?,?::jsonb,?,?) ON CONFLICT (business_id,idempotency_key) DO NOTHING RETURNING id",
                rs -> rs.next() ? Optional.of(rs.getObject(1, UUID.class)) : Optional.empty(),
                businessId, roomId, clientId, startsAt, endsAt, totalPrice, priceBreakdownJson, idempotencyKey, fingerprint);
    }

    public int updateMove(UUID businessId, UUID id, UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt,
                          BigDecimal totalPrice, String priceBreakdownJson, int version) {
        return jdbc.update("UPDATE booking SET room_id=?,starts_at=?,ends_at=?,total_price=?,price_breakdown=?::jsonb,version=version+1 "
                        + "WHERE business_id=? AND id=? AND version=? AND status='CONFIRMED'",
                roomId, startsAt, endsAt, totalPrice, priceBreakdownJson, businessId, id, version);
    }

    public int cancel(UUID businessId, UUID id, UUID ownerClientId) {
        String sql = "UPDATE booking SET status='CANCELLED',version=version+1 WHERE business_id=? AND id=? AND status='CONFIRMED'"
                + (ownerClientId == null ? "" : " AND client_id=?");
        return ownerClientId == null ? jdbc.update(sql, businessId, id) : jdbc.update(sql, businessId, id, ownerClientId);
    }

    public boolean hasWebhookEndpoint(UUID businessId) {
        Integer configured = jdbc.queryForObject("SELECT count(*) FROM webhook_endpoint WHERE business_id=?", Integer.class, businessId);
        return configured != null && configured > 0;
    }

    public void insertOutboxEvent(UUID businessId, String type, String payloadJson) {
        jdbc.update("INSERT INTO outbox_event(business_id,type,payload) VALUES (?,?,?::jsonb)", businessId, type, payloadJson);
    }

    public Optional<String> findIdempotencyFingerprint(UUID businessId, UUID bookingId) {
        return jdbc.query("SELECT idempotency_fingerprint FROM booking WHERE business_id=? AND id=?",
                rs -> rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty(), businessId, bookingId);
    }

    public Optional<Booking> findById(UUID businessId, UUID id) {
        return jdbc.query("SELECT b.id,b.business_id,b.room_id,r.name,b.starts_at,b.ends_at,b.status,b.total_price,b.version,"
                        + "u.id client_id,u.name client_name,u.phone,b.price_breakdown "
                        + "FROM booking b JOIN room r ON r.id=b.room_id JOIN app_user u ON u.id=b.client_id "
                        + "WHERE b.business_id=? AND b.id=?",
                rs -> {
                    if (!rs.next()) return Optional.empty();
                    List<?> breakdown;
                    try { breakdown = json.readValue(rs.getString("price_breakdown"), List.class); } catch (Exception e) { breakdown = List.of(); }
                    ClientDto client = new ClientDto(rs.getObject("client_id", UUID.class), rs.getString("client_name"), rs.getString("phone"));
                    return Optional.of(new Booking(
                            rs.getObject("id", UUID.class), rs.getObject("business_id", UUID.class),
                            rs.getObject("room_id", UUID.class), rs.getString("name"),
                            rs.getObject("starts_at", OffsetDateTime.class), rs.getObject("ends_at", OffsetDateTime.class),
                            rs.getString("status"), rs.getBigDecimal("total_price"), rs.getInt("version"), client, breakdown));
                }, businessId, id);
    }

    public int countOverlapping(UUID roomId, OffsetDateTime startsAt, OffsetDateTime endsAt) {
        Integer occupied = jdbc.queryForObject("SELECT count(*) FROM booking WHERE room_id=? AND status='CONFIRMED' AND starts_at < ? AND ends_at > ?",
                Integer.class, roomId, endsAt, startsAt);
        return occupied == null ? 0 : occupied;
    }

    public record BookingRef(UUID id, UUID businessId) {}
}
