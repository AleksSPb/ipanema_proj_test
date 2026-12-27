package ru.booking.identity;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.booking.tenant.BusinessDto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class IdentityController {
    private final IdentityService service;

    public IdentityController(IdentityService service) { this.service = service; }

    @PostMapping("/auth/code")
    public ResponseEntity<Void> requestCode(@RequestBody PhoneRequest request) {
        service.requestCode(request.phone());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/auth/verify")
    public Map<String, String> verify(@RequestBody VerifyRequest request) {
        return Map.of("token", service.verify(request.phone(), request.code()));
    }

    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal UUID userId) {
        IdentityService.MeResult result = service.me(userId);
        List<BusinessDto> businesses = result.businesses().stream().map(BusinessDto::from).toList();
        return Map.of("id", result.user().id(), "phone", result.user().phone(),
                "name", result.user().name() == null ? "" : result.user().name(), "businesses", businesses);
    }

    public record PhoneRequest(String phone) {}
    public record VerifyRequest(String phone, String code) {}
}
