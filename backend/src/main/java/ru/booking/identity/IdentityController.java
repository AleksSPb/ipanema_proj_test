package ru.booking.identity;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.booking.tenant.BusinessController.BusinessDto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class IdentityController {
    private final JdbcTemplate jdbc;
    private final JwtService tokens;
    private final boolean testMode;
    private final String testCode;

    public IdentityController(JdbcTemplate jdbc, JwtService tokens,
                              @Value("${app.auth.test-mode:true}") boolean testMode,
                              @Value("${app.auth.test-code:0000}") String testCode) {
        this.jdbc = jdbc; this.tokens = tokens; this.testMode = testMode; this.testCode = testCode;
    }

    @PostMapping("/auth/code")
    public ResponseEntity<Void> requestCode(@RequestBody PhoneRequest request) {
        validatePhone(request.phone());
        if (!testMode) throw new IllegalStateException("No SMS provider is configured");
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/auth/verify")
    public Map<String, String> verify(@RequestBody VerifyRequest request) {
        validatePhone(request.phone());
        if (!testMode || !testCode.equals(request.code())) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.UNAUTHORIZED, "Invalid verification code");
        UUID userId = jdbc.queryForObject("INSERT INTO app_user(phone) VALUES (?) ON CONFLICT(phone) DO UPDATE SET phone=excluded.phone RETURNING id",
                UUID.class, request.phone());
        return Map.of("token", tokens.issue(userId));
    }

    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal UUID userId) {
        Map<String, Object> user = jdbc.queryForMap("SELECT id, phone, name FROM app_user WHERE id=?", userId);
        List<BusinessDto> businesses = jdbc.query("SELECT b.id,b.name,b.slug,b.timezone FROM business b JOIN business_member m ON m.business_id=b.id WHERE m.user_id=? ORDER BY b.name",
                (rs, row) -> new BusinessDto(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("slug"), rs.getString("timezone")), userId);
        return Map.of("id", user.get("id"), "phone", user.get("phone"), "name", user.get("name") == null ? "" : user.get("name"), "businesses", businesses);
    }

    private static void validatePhone(String phone) {
        if (phone == null || !phone.matches("\\+[0-9]{10,15}")) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST, "Phone must use international format");
    }
    public record PhoneRequest(String phone) {}
    public record VerifyRequest(String phone, String code) {}
}
