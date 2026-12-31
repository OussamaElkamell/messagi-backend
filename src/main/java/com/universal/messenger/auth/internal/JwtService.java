package com.universal.messenger.auth.internal;

import com.universal.messenger.shared.AppProperties;
import com.universal.messenger.shared.security.AuthUser;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

/** Issues short-lived HS256 access tokens. Organization roles are deliberately NOT embedded:
 * they are resolved per request, so a role change or removal applies immediately. */
@Component
class JwtService {

    static final String TOKEN_TYPE_CLAIM = "typ";
    static final String ACCESS_TOKEN_TYPE = "access";
    /** Issue time in epoch milliseconds: {@code iat} has only second precision, too coarse for revocation cut-offs. */
    static final String ISSUED_AT_MILLIS_CLAIM = "iat_ms";

    private final JwtEncoder encoder;
    private final AppProperties.Jwt config;

    JwtService(AppProperties props) {
        this.config = props.jwt();
        this.encoder = NimbusJwtEncoder.withSecretKey(secretKey(config.secret())).build();
    }

    AccessToken issue(UUID userId, String email, UUID sessionId) {
        Instant now = Instant.now();
        Instant expiresAt = now.plus(config.accessTokenTtl());
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer(config.issuer())
                .subject(userId.toString())
                .issuedAt(now)
                .expiresAt(expiresAt)
                .id(UUID.randomUUID().toString())
                .claim("email", email)
                .claim(TOKEN_TYPE_CLAIM, ACCESS_TOKEN_TYPE)
                .claim(ISSUED_AT_MILLIS_CLAIM, now.toEpochMilli());
        if (sessionId != null) {
            claims.claim(AuthUser.SESSION_CLAIM, sessionId.toString());
        }
        String token = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims.build()))
                .getTokenValue();
        return new AccessToken(token, expiresAt);
    }

    /** Decodes the configured secret (base64, or raw text) and refuses weak keys at startup. */
    static SecretKey secretKey(String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("JWT_SECRET is not set. Generate one with: openssl rand -base64 64");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(secret);
        } catch (IllegalArgumentException notBase64) {
            bytes = secret.getBytes(StandardCharsets.UTF_8);
        }
        if (bytes.length < 32) {
            throw new IllegalStateException("JWT_SECRET must be at least 256 bits (32 bytes)");
        }
        return new SecretKeySpec(bytes, "HmacSHA256");
    }

    record AccessToken(String value, Instant expiresAt) {
    }
}
