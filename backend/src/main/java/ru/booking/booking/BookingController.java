package ru.booking.booking;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.booking.pricing.Quote;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class BookingController {
    private final BookingService service;

    public BookingController(BookingService service) { this.service = service; }

    @GetMapping("/businesses/{bid}/bookings")
    public List<BookingDto> listAdmin(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid,
                                      @RequestParam OffsetDateTime from, @RequestParam OffsetDateTime to) {
        return service.listAdmin(userId, bid, from, to);
    }

    @PostMapping("/businesses/{bid}/bookings")
    @ResponseStatus(HttpStatus.CREATED)
    public BookingDto createAdmin(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid, @RequestBody AdminCreate body) {
        return service.createAdmin(userId, bid, body);
    }

    @PatchMapping("/businesses/{bid}/bookings/{id}")
    public BookingDto move(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid,
                           @PathVariable UUID id, @RequestBody MoveRequest body) {
        return service.move(userId, bid, id, body);
    }

    @PostMapping("/businesses/{bid}/bookings/{id}/cancel")
    public BookingDto cancelAdmin(@AuthenticationPrincipal UUID userId, @PathVariable UUID bid, @PathVariable UUID id) {
        return service.cancelAdmin(userId, bid, id);
    }

    @GetMapping("/public/{slug}/rooms")
    public Map<String, Object> publicRooms(@PathVariable String slug) {
        return service.publicRooms(slug);
    }

    @GetMapping("/public/{slug}/rooms/{id}/availability")
    public Map<String, Object> availability(@PathVariable String slug, @PathVariable UUID id,
                                            @RequestParam LocalDate date,
                                            @RequestParam(required = false) Integer durationMinutes) {
        return service.availability(slug, id, date, durationMinutes);
    }

    @PostMapping("/public/{slug}/quote")
    public Quote quotePublic(@PathVariable String slug, @RequestBody SlotRequest request) {
        return service.quotePublic(slug, request);
    }

    @PostMapping("/public/{slug}/bookings")
    @ResponseStatus(HttpStatus.CREATED)
    public BookingDto createClient(@AuthenticationPrincipal UUID userId, @PathVariable String slug,
                                   @RequestHeader("Idempotency-Key") String key, @RequestBody ClientCreate body) {
        return service.createClient(userId, slug, key, body);
    }

    @GetMapping("/me/bookings")
    public List<Map<String, Object>> myBookings(@AuthenticationPrincipal UUID userId) {
        return service.myBookings(userId);
    }

    @PostMapping("/me/bookings/{id}/cancel")
    public BookingDto cancelMine(@AuthenticationPrincipal UUID userId, @PathVariable UUID id) {
        return service.cancelMine(userId, id);
    }
}
