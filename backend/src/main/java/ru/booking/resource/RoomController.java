package ru.booking.resource;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.booking.pricing.ScheduleInterval;
import ru.booking.pricing.TariffRule;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/businesses/{bid}/rooms")
public class RoomController {
    private final RoomService service;

    public RoomController(RoomService service) { this.service = service; }

    @GetMapping
    public List<RoomDto> list(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid) {
        return service.list(userId, bid);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RoomDto create(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid, @RequestBody RoomCreate body) {
        return service.create(userId, bid, body);
    }

    @PutMapping("/{id}")
    public RoomDto update(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid,
                          @PathVariable UUID id, @RequestBody RoomUpdate body) {
        return service.update(userId, bid, id, body);
    }

    @GetMapping("/{id}/schedule")
    public List<ScheduleInterval> schedule(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid, @PathVariable UUID id) {
        return service.schedule(userId, bid, id);
    }

    @PutMapping("/{id}/schedule")
    public List<ScheduleInterval> replaceSchedule(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid,
                                                  @PathVariable UUID id, @RequestBody List<ScheduleInterval> intervals) {
        return service.replaceSchedule(userId, bid, id, intervals);
    }

    @GetMapping("/{id}/tariffs")
    public List<TariffRule> tariffs(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid, @PathVariable UUID id) {
        return service.tariffs(userId, bid, id);
    }

    @PutMapping("/{id}/tariffs")
    public List<TariffRule> replaceTariffs(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid,
                                           @PathVariable UUID id, @RequestBody List<TariffRule> rules) {
        return service.replaceTariffs(userId, bid, id, rules);
    }
}
