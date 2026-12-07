package com.universal.messenger.shared.ratelimit;

import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.shared.security.Tokens;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Fixed-window rate limiter backed by Redis, shared across all backend instances.
 * Keys are hashed so identifiers such as email addresses are never stored in Redis.
 * If Redis is unreachable the limiter fails open (logs a warning) so an outage of the
 * cache does not take authentication down.
 */
@Component
public class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);

    private final StringRedisTemplate redis;

    public RateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void check(String bucket, String key, int limit, Duration window) {
        String redisKey = "rl:" + bucket + ":" + Tokens.sha256Hex(key == null ? "unknown" : key);
        Long count;
        try {
            count = redis.opsForValue().increment(redisKey);
            if (count != null && count == 1L) {
                redis.expire(redisKey, window);
            }
        } catch (RuntimeException e) {
            log.warn("Rate limiter unavailable for bucket {}: {}", bucket, e.getMessage());
            return;
        }
        if (count != null && count > limit) {
            throw ApiException.tooManyRequests("Too many attempts. Please wait a moment and try again.");
        }
    }
}
