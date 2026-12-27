package ru.booking.resource;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.booking.common.ApiErrors;
import ru.booking.pricing.ScheduleInterval;
import ru.booking.pricing.TariffRule;
import ru.booking.tenant.BusinessService;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

@Service
public class RoomService {
    private final RoomRepository rooms;
    private final BusinessService businesses;

    public RoomService(RoomRepository rooms, BusinessService businesses) {
        this.rooms = rooms; this.businesses = businesses;
    }

    public List<RoomDto> list(UUID userId, UUID bid) {
        businesses.requireMember(bid, userId);
        return rooms.findAll(bid).stream().map(RoomService::dto).toList();
    }

    public RoomDto create(UUID userId, UUID bid, RoomCreate body) {
        businesses.requireMember(bid, userId);
        validateRoom(body.name(), body.slotMinutes(), body.minDurationMinutes());
        return dto(rooms.insert(bid, body.name().trim(), body.slotMinutes(), body.minDurationMinutes()));
    }

    public RoomDto update(UUID userId, UUID bid, UUID id, RoomUpdate body) {
        businesses.requireMember(bid, userId);
        validateRoom(body.name(), body.slotMinutes(), body.minDurationMinutes());
        return rooms.update(bid, id, body.name().trim(), body.slotMinutes(), body.minDurationMinutes(), body.active())
                .map(RoomService::dto)
                .orElseThrow(() -> ApiErrors.notFound("Room not found"));
    }

    public List<ScheduleInterval> schedule(UUID userId, UUID bid, UUID id) {
        businesses.requireMember(bid, userId);
        requireRoom(bid, id);
        return rooms.findSchedule(bid, id);
    }

    @Transactional
    public List<ScheduleInterval> replaceSchedule(UUID userId, UUID bid, UUID id, List<ScheduleInterval> intervals) {
        businesses.requireMember(bid, userId);
        requireRoom(bid, id);
        if (intervals == null) throw ApiErrors.bad("Schedule must be an array");
        ensureFutureBookingsFitSchedule(bid, id, intervals);
        try {
            rooms.replaceSchedule(bid, id, intervals);
        } catch (DataIntegrityViolationException e) {
            throw ApiErrors.conflict("Schedule intervals overlap or are invalid");
        }
        return intervals;
    }

    public List<TariffRule> tariffs(UUID userId, UUID bid, UUID id) {
        businesses.requireMember(bid, userId);
        requireRoom(bid, id);
        return rooms.findTariffs(bid, id);
    }

    @Transactional
    public List<TariffRule> replaceTariffs(UUID userId, UUID bid, UUID id, List<TariffRule> rules) {
        businesses.requireMember(bid, userId);
        requireRoom(bid, id);
        if (rules == null) throw ApiErrors.bad("Tariffs must be an array");
        try {
            rooms.replaceTariffs(bid, id, rules);
        } catch (DataIntegrityViolationException e) {
            throw ApiErrors.conflict("Tariff intervals overlap or are invalid");
        }
        return rules;
    }

    public List<Room> activeRooms(UUID bid) {
        return rooms.findActive(bid);
    }

    public Room requireActiveConfig(UUID bid, UUID id) {
        return rooms.findById(bid, id)
                .filter(Room::active)
                .orElseThrow(() -> ApiErrors.notFound("Active room not found"));
    }

    public List<ScheduleInterval> findSchedule(UUID bid, UUID id) {
        return rooms.findSchedule(bid, id);
    }

    public List<TariffRule> findTariffs(UUID bid, UUID id) {
        return rooms.findTariffs(bid, id);
    }

    private void requireRoom(UUID bid, UUID id) {
        if (!rooms.exists(bid, id)) throw ApiErrors.notFound("Room not found");
    }

    private static void validateRoom(String name, int slotMinutes, int minDurationMinutes) {
        if (name == null || name.isBlank() || slotMinutes <= 0 || minDurationMinutes <= 0
                || minDurationMinutes % slotMinutes != 0) {
            throw ApiErrors.bad("minDurationMinutes must be a positive multiple of slotMinutes");
        }
    }

    private void ensureFutureBookingsFitSchedule(UUID bid, UUID roomId, List<ScheduleInterval> intervals) {
        ZoneId zone = ZoneId.of(businesses.timezoneById(bid));
        OffsetDateTime now = OffsetDateTime.now(zone);
        int slotMinutes = rooms.findById(bid, roomId)
                .orElseThrow(() -> ApiErrors.notFound("Room not found")).slotMinutes();
        for (BookedSlot booking : rooms.findFutureConfirmed(bid, roomId, now)) {
            if (!isCoveredBySchedule(booking, intervals, zone, slotMinutes, now)) {
                throw ApiErrors.conflict("Нельзя закрыть время действующей брони. Сначала отмените бронь клиента.");
            }
        }
    }

    private static boolean isCoveredBySchedule(BookedSlot booking, List<ScheduleInterval> intervals,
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

    private static RoomDto dto(Room room) {
        return new RoomDto(room.id(), room.name(), room.slotMinutes(),
                room.minDurationMinutes(), room.active());
    }
}
