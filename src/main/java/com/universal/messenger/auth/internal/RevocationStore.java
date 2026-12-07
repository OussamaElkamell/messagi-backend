package com.universal.messenger.auth.internal;

import com.universal.messenger.shared.AppProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Makes short-lived access tokens revocable before they expire, shared across instances:
 * <ul>
 *   <li>a per-token deny list (logout), and</li>
 *   <li>a per-user "issued before" cut-off (password change/reset, account disable).</li>
 * </ul>
 * Entries live only as long as an access token can, so Redis stays small.
 */
@Component
class RevocationStore {

    private final StringRedisTemplate redis;
    private final Duration accessTtl;

    RevocationStore(StringRedisTemplate redis, AppProperties props) {
        this.redis = redis;
        this.accessTtl = props.jwt().accessTokenTtl();
    }

    void denyToken(String jti, Instant expiresAt) {
        Duration ttl = Duration.between(Instant.now(), expiresAt);
        if (jti != null && !ttl.isNegative() && !ttl.isZero()) {
            redis.opsForValue().set(denyKey(jti), "1", ttl);
        }
    }

    /** Invalidates every access token of the user issued strictly before {@code cutoff} (millisecond precision). */
    void revokeIssuedBefore(UUID userId, Instant cutoff) {
        redis.opsForValue().set(cutoffKey(userId), Long.toString(cutoff.toEpochMilli()), accessTtl.plusMinutes(1));
    }

    boolean isRevoked(String jti, UUID userId, Instant issuedAt) {
        List<String> values = redis.opsForValue().multiGet(Arrays.asList(denyKey(jti), cutoffKey(userId)));
        if (values == null) {
            return false;
        }
        if (values.get(0) != null) {
            return true;
        }
        String cutoff = values.get(1);
        return cutoff != null && (issuedAt == null || issuedAt.toEpochMilli() < Long.parseLong(cutoff));
    }

    private static String denyKey(String jti) {
        return "auth:deny:" + jti;
    }

    private static String cutoffKey(UUID userId) {
        return "auth:cutoff:" + userId;
    }
}
