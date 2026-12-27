package ru.booking.identity;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.booking.common.ApiErrors;
import ru.booking.tenant.Business;
import ru.booking.tenant.BusinessRepository;

import java.util.List;
import java.util.UUID;

@Service
public class IdentityService {
    private final UserRepository users;
    private final BusinessRepository businesses;
    private final JwtService tokens;
    private final boolean testMode;
    private final String testCode;

    public IdentityService(UserRepository users, BusinessRepository businesses, JwtService tokens,
                           @Value("${app.auth.test-mode:true}") boolean testMode,
                           @Value("${app.auth.test-code:0000}") String testCode) {
        this.users = users; this.businesses = businesses; this.tokens = tokens;
        this.testMode = testMode; this.testCode = testCode;
    }

    public void requestCode(String phone) {
        validatePhone(phone);
        if (!testMode) throw new IllegalStateException("No SMS provider is configured");
    }

    public String verify(String phone, String code) {
        validatePhone(phone);
        if (!testMode || !testCode.equals(code)) throw ApiErrors.unauthorized("Invalid verification code");
        return tokens.issue(users.upsertByPhone(phone));
    }

    public MeResult me(UUID userId) {
        User user = users.findById(userId).orElseThrow(() -> ApiErrors.notFound("User not found"));
        List<Business> memberBusinesses = businesses.findByUser(userId);
        return new MeResult(user, memberBusinesses);
    }

    private static void validatePhone(String phone) {
        if (phone == null || !phone.matches("\\+[0-9]{10,15}")) {
            throw ApiErrors.bad("Phone must use international format");
        }
    }

    public record MeResult(User user, List<Business> businesses) {}
}
