package ru.booking.resource;

import org.springframework.jdbc.core.JdbcTemplate;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.springframework.stereotype.Repository;
import ru.booking.pricing.ScheduleInterval;
import ru.booking.pricing.TariffRule;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class RoomRepository {
    private final JdbcTemplate jdbc;

    public RoomRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public List<Room> findAll(UUID businessId) {
        return jdbc.query("SELECT id,name,slot_minutes,min_duration_minutes,active FROM room WHERE business_id=? ORDER BY name",
                RoomRepository::mapRoom, businessId);
    }

    public List<Room> findActive(UUID businessId) {
        return jdbc.query("SELECT id,name,slot_minutes,min_duration_minutes,active FROM room WHERE business_id=? AND active=true ORDER BY name",
                RoomRepository::mapRoom, businessId);
    }

    public Optional<Room> findById(UUID businessId, UUID id) {
        return jdbc.query("SELECT id,name,slot_minutes,min_duration_minutes,active FROM room WHERE business_id=? AND id=?",
                RoomRepository::mapRoom, businessId, id).stream().findFirst();
    }

    public Room insert(UUID businessId, String name, int slotMinutes, int minDurationMinutes) {
        return jdbc.queryForObject("INSERT INTO room(business_id,name,slot_minutes,min_duration_minutes) VALUES (?,?,?,?) RETURNING id,name,slot_minutes,min_duration_minutes,active",
                RoomRepository::mapRoom, businessId, name, slotMinutes, minDurationMinutes);
    }

    public Optional<Room> update(UUID businessId, UUID id, String name, int slotMinutes, int minDurationMinutes, boolean active) {
        return jdbc.query("UPDATE room SET name=?,slot_minutes=?,min_duration_minutes=?,active=? WHERE business_id=? AND id=? RETURNING id,name,slot_minutes,min_duration_minutes,active",
                RoomRepository::mapRoom, name, slotMinutes, minDurationMinutes, active, businessId, id).stream().findFirst();
    }

    public boolean exists(UUID businessId, UUID id) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM room WHERE business_id=? AND id=?", Integer.class, businessId, id);
        return count != null && count > 0;
    }

    public List<ScheduleInterval> findSchedule(UUID businessId, UUID roomId) {
        return jdbc.query("SELECT day_of_week,open_minute,close_minute FROM room_schedule WHERE business_id=? AND room_id=? ORDER BY day_of_week,open_minute",
                (rs, row) -> new ScheduleInterval(rs.getInt(1), rs.getInt(2), rs.getInt(3)), businessId, roomId);
    }

    public void replaceSchedule(UUID businessId, UUID roomId, List<ScheduleInterval> intervals) {
        jdbc.update("DELETE FROM room_schedule WHERE business_id=? AND room_id=?", businessId, roomId);
        for (ScheduleInterval interval : intervals) {
            jdbc.update("INSERT INTO room_schedule(business_id,room_id,day_of_week,open_minute,close_minute) VALUES (?,?,?,?,?)",
                    businessId, roomId, interval.dayOfWeek(), interval.openMinute(), interval.closeMinute());
        }
    }

    public List<TariffRule> findTariffs(UUID businessId, UUID roomId) {
        return jdbc.query("SELECT day_of_week,from_minute,to_minute,min_duration_minutes,price_per_hour FROM tariff_rule WHERE business_id=? AND room_id=? ORDER BY day_of_week,from_minute,min_duration_minutes",
                (rs, row) -> new TariffRule(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getBigDecimal(5)), businessId, roomId);
    }

    public void replaceTariffs(UUID businessId, UUID roomId, List<TariffRule> rules) {
        jdbc.update("DELETE FROM tariff_rule WHERE business_id=? AND room_id=?", businessId, roomId);
        for (TariffRule rule : rules) {
            jdbc.update("INSERT INTO tariff_rule(business_id,room_id,day_of_week,from_minute,to_minute,min_duration_minutes,price_per_hour) VALUES (?,?,?,?,?,?,?)",
                    businessId, roomId, rule.dayOfWeek(), rule.fromMinute(), rule.toMinute(),
                    rule.minDurationMinutes(), rule.pricePerHour());
        }
    }

    public List<BookedSlot> findFutureConfirmed(UUID businessId, UUID roomId, OffsetDateTime now) {
        return jdbc.query("SELECT starts_at,ends_at FROM booking WHERE business_id=? AND room_id=? AND status='CONFIRMED' AND ends_at > ?",
                (rs, row) -> new BookedSlot(rs.getObject("starts_at", OffsetDateTime.class),
                        rs.getObject("ends_at", OffsetDateTime.class)), businessId, roomId, now);
    }

    private static Room mapRoom(ResultSet rs, int rowNum) throws SQLException {
        return new Room(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("slot_minutes"),
                rs.getInt("min_duration_minutes"), rs.getBoolean("active"));
    }
}
