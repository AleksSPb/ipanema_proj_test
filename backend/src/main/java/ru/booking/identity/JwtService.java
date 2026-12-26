package ru.booking.identity;

import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

@Service
public class JwtService {
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private final String secret;
    private final Duration ttl;
    private final ObjectMapper mapper;

    public JwtService(@Value("${app.auth.jwt-secret}") String secret,
                      @Value("${app.auth.token-ttl:PT12H}") Duration ttl,
                      ObjectMapper mapper) {
        if (secret.getBytes(StandardCharsets.UTF_8).length < 32) throw new IllegalArgumentException("JWT secret must be at least 32 bytes");
        this.secret = secret;
        this.ttl = ttl;
        this.mapper = mapper;
    }

    public String issue(UUID userId) {
        try {
            String header = ENCODER.encodeToString(mapper.writeValueAsBytes(Map.of("alg", "HS256", "typ", "JWT")));
            String payload = ENCODER.encodeToString(mapper.writeValueAsBytes(Map.of(
                    "sub", userId.toString(), "iat", Instant.now().getEpochSecond(), "exp", Instant.now().plus(ttl).getEpochSecond())));
            String signingInput = header + "." + payload;
            return signingInput + "." + ENCODER.encodeToString(sign(signingInput));
        } catch (Exception e) {
            throw new IllegalStateException("Could not create access token", e);
        }
    }

    public UUID verify(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3) throw new IllegalArgumentException("Invalid token");
            byte[] expected = sign(parts[0] + "." + parts[1]);
            if (!java.security.MessageDigest.isEqual(expected, DECODER.decode(parts[2]))) throw new IllegalArgumentException("Invalid token signature");
            Map<?, ?> claims = mapper.readValue(DECODER.decode(parts[1]), Map.class);
            if (((Number) claims.get("exp")).longValue() <= Instant.now().getEpochSecond()) throw new IllegalArgumentException("Token expired");
            return UUID.fromString((String) claims.get("sub"));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid token", e);
        }
    }

    private byte[] sign(String value) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
    }
}
