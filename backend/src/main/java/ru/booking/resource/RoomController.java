package ru.booking.resource;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import ru.booking.pricing.ScheduleInterval;
import ru.booking.pricing.TariffRule;
import ru.booking.tenant.BusinessService;

import java.util.List;
import java.util.UUID;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

@RestController
@RequestMapping("/api/v1/businesses/{bid}/rooms")
public class RoomController {
    private final JdbcTemplate jdbc;
    private final BusinessService businessService;
    public RoomController(JdbcTemplate jdbc, BusinessService businessService) {
        this.jdbc = jdbc; this.businessService = businessService;
    }

    @GetMapping
    public List<RoomDto> list(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid) {
        member(bid, userId);
        return jdbc.query("SELECT id,name,slot_minutes,min_duration_minutes,active FROM room WHERE business_id=? ORDER BY name",
                (rs, row) -> room(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("slot_minutes"), rs.getInt("min_duration_minutes"), rs.getBoolean("active")), bid);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RoomDto create(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid, @RequestBody RoomCreate body) {
        member(bid, userId); validRoom(body.name(), body.slotMinutes(), body.minDurationMinutes());
        return jdbc.queryForObject("INSERT INTO room(business_id,name,slot_minutes,min_duration_minutes) VALUES (?,?,?,?) RETURNING id,name,slot_minutes,min_duration_minutes,active",
                (rs, row) -> room(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("slot_minutes"), rs.getInt("min_duration_minutes"), rs.getBoolean("active")),
                bid, body.name().trim(), body.slotMinutes(), body.minDurationMinutes());
    }

    @PutMapping("/{id}")
    public RoomDto update(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid, @PathVariable UUID id, @RequestBody RoomUpdate body) {
        member(bid, userId); validRoom(body.name(), body.slotMinutes(), body.minDurationMinutes());
        RoomDto updated = jdbc.query("UPDATE room SET name=?,slot_minutes=?,min_duration_minutes=?,active=? WHERE business_id=? AND id=? RETURNING id,name,slot_minutes,min_duration_minutes,active",
                rs -> rs.next() ? room(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("slot_minutes"), rs.getInt("min_duration_minutes"), rs.getBoolean("active")) : null,
                body.name().trim(), body.slotMinutes(), body.minDurationMinutes(), body.active(), bid, id);
        if (updated == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found");
        return updated;
    }

    @GetMapping("/{id}/schedule")
    public List<ScheduleInterval> schedule(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid, @PathVariable UUID id) {
        member(bid, userId); requireRoom(bid, id);
        return jdbc.query("SELECT day_of_week,open_minute,close_minute FROM room_schedule WHERE business_id=? AND room_id=? ORDER BY day_of_week,open_minute",
                (rs, row) -> new ScheduleInterval(rs.getInt(1), rs.getInt(2), rs.getInt(3)), bid, id);
    }

    @PutMapping("/{id}/schedule")
    @Transactional
    public List<ScheduleInterval> replaceSchedule(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid,
                                                  @PathVariable UUID id, @RequestBody List<ScheduleInterval> intervals) {
        member(bid, userId); requireRoom(bid, id);
        if (intervals == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Schedule must be an array");
        ensureFutureBookingsFitSchedule(bid, id, intervals);
        try {
            jdbc.update("DELETE FROM room_schedule WHERE business_id=? AND room_id=?", bid, id);
            for (ScheduleInterval interval : intervals) jdbc.update("INSERT INTO room_schedule(business_id,room_id,day_of_week,open_minute,close_minute) VALUES (?,?,?,?,?)",
                    bid, id, interval.dayOfWeek(), interval.openMinute(), interval.closeMinute());
        } catch (DataIntegrityViolationException e) { throw new ResponseStatusException(HttpStatus.CONFLICT, "Schedule intervals overlap or are invalid"); }
        return intervals;
    }

    private void ensureFutureBookingsFitSchedule(UUID bid, UUID roomId, List<ScheduleInterval> intervals) {
        String timezone = jdbc.queryForObject("SELECT timezone FROM business WHERE id=?", String.class, bid);
        Integer slotMinutes = jdbc.queryForObject("SELECT slot_minutes FROM room WHERE business_id=? AND id=?", Integer.class, bid, roomId);
        ZoneId zone = ZoneId.of(timezone);
        OffsetDateTime now = OffsetDateTime.now(zone);
        List<BookedInterval> bookings = jdbc.query(
                "SELECT starts_at,ends_at FROM booking WHERE business_id=? AND room_id=? AND status='CONFIRMED' AND ends_at > ?",
                (rs, row) -> new BookedInterval(rs.getObject("starts_at", OffsetDateTime.class),
                        rs.getObject("ends_at", OffsetDateTime.class)), bid, roomId, now);
        for (BookedInterval booking : bookings) {
            if (!isCoveredBySchedule(booking, intervals, zone, slotMinutes, now)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Нельзя закрыть время действующей брони. Сначала отмените бронь клиента.");
            }
        }
    }

    private static boolean isCoveredBySchedule(BookedInterval booking, List<ScheduleInterval> intervals,
                                               ZoneId zone, int slotMinutes, OffsetDateTime now) {
        ZonedDateTime end = booking.endsAt().atZoneSameInstant(zone);
        ZonedDateTime cursor = booking.startsAt().atZoneSameInstant(zone);
        while (cursor.toInstant().isBefore(end.toInstant())) {
            ZonedDateTime next = cursor.plusMinutes(slotMinutes);
            if (next.toInstant().isAfter(end.toInstant())) next = end;
            if (next.toInstant().isAfter(now.toInstant())) {
                int weekday = cursor.getDayOfWeek().getValue();
                int openMinute = cursor.getHour() * 60 + cursor.getMinute();
                int closeMinute = next.toLocalDate().equals(cursor.toLocalDate())
                        ? next.getHour() * 60 + next.getMinute() : 1440;
                boolean covered = intervals.stream().anyMatch(interval -> interval.dayOfWeek() == weekday
                        && interval.openMinute() <= openMinute && interval.closeMinute() >= closeMinute);
                if (!covered) return false;
            }
            cursor = next;
        }
        return true;
    }

    private record BookedInterval(OffsetDateTime startsAt, OffsetDateTime endsAt) {}

    @GetMapping("/{id}/tariffs")
    public List<TariffRule> tariffs(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid, @PathVariable UUID id) {
        member(bid, userId); requireRoom(bid, id);
        return jdbc.query("SELECT day_of_week,from_minute,to_minute,min_duration_minutes,price_per_hour FROM tariff_rule WHERE business_id=? AND room_id=? ORDER BY day_of_week,from_minute,min_duration_minutes",
                (rs, row) -> new TariffRule(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getBigDecimal(5)), bid, id);
    }

    @PutMapping("/{id}/tariffs")
    @Transactional
    public List<TariffRule> replaceTariffs(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid,
                                           @PathVariable UUID id, @RequestBody List<TariffRule> rules) {
        member(bid, userId); requireRoom(bid, id);
        if (rules == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tariffs must be an array");
        try {
            jdbc.update("DELETE FROM tariff_rule WHERE business_id=? AND room_id=?", bid, id);
            for (TariffRule rule : rules) jdbc.update("INSERT INTO tariff_rule(business_id,room_id,day_of_week,from_minute,to_minute,min_duration_minutes,price_per_hour) VALUES (?,?,?,?,?,?,?)",
                    bid, id, rule.dayOfWeek(), rule.fromMinute(), rule.toMinute(), rule.minDurationMinutes(), rule.pricePerHour());
        } catch (DataIntegrityViolationException e) { throw new ResponseStatusException(HttpStatus.CONFLICT, "Tariff intervals overlap or are invalid"); }
        return rules;
    }

    private void member(UUID bid, UUID userId) { businessService.requireMember(bid, userId); }
    private void requireRoom(UUID bid, UUID id) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM room WHERE business_id=? AND id=?", Integer.class, bid, id);
        if (count == null || count == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found");
    }
    private static void validRoom(String name, int slotMinutes, int minDurationMinutes) {
        if (name == null || name.isBlank() || slotMinutes <= 0 || minDurationMinutes <= 0 || minDurationMinutes % slotMinutes != 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "minDurationMinutes must be a positive multiple of slotMinutes");
    }
    private static RoomDto room(UUID id, String name, int slotMinutes, int minDurationMinutes, boolean active) {
        return new RoomDto(id, name, slotMinutes, minDurationMinutes, active);
    }
    public record RoomDto(UUID id, String name, int slotMinutes, int minDurationMinutes, boolean active) {}
    public record RoomCreate(String name, int slotMinutes, int minDurationMinutes) {}
    public record RoomUpdate(String name, int slotMinutes, int minDurationMinutes, boolean active) {}
}
