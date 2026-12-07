package com.universal.messenger.realtime;

import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Online presence shared by all instances. Each user has a Redis sorted set of their live
 * WebSocket sessions, scored by an expiry that the owning instance keeps pushing forward.
 * A user is online while at least one session has not expired, so sessions of a crashed
 * instance disappear on their own after {@link #SESSION_TTL}.
 */
@Service
public class PresenceService {

    public static final Duration SESSION_TTL = Duration.ofSeconds(90);

    private final StringRedisTemplate redis;

    PresenceService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public boolean isOnline(UUID userId) {
        Long live = redis.opsForZSet().count(key(userId), System.currentTimeMillis(), Double.POSITIVE_INFINITY);
        return live != null && live > 0;
    }

    public Set<UUID> onlineAmong(Collection<UUID> userIds) {
        Set<UUID> online = new HashSet<>();
        for (UUID id : userIds) {
            if (isOnline(id)) {
                online.add(id);
            }
        }
        return online;
    }

    /** Records a live session; returns true if the user was offline before. */
    public boolean sessionUp(UUID userId, String sessionKey) {
        boolean wasOnline = isOnline(userId);
        String key = key(userId);
        long now = System.currentTimeMillis();
        redis.opsForZSet().removeRangeByScore(key, Double.NEGATIVE_INFINITY, now);
        redis.opsForZSet().add(key, sessionKey, now + SESSION_TTL.toMillis());
        redis.expire(key, SESSION_TTL.multipliedBy(2));
        return !wasOnline;
    }

    /** Extends a live session's expiry (called periodically by the instance holding it). */
    public void sessionAlive(UUID userId, String sessionKey) {
        String key = key(userId);
        redis.opsForZSet().add(key, sessionKey, System.currentTimeMillis() + SESSION_TTL.toMillis());
        redis.expire(key, SESSION_TTL.multipliedBy(2));
    }

    /** Removes a session; returns true if that was the user's last live session. */
    public boolean sessionDown(UUID userId, String sessionKey) {
        redis.opsForZSet().remove(key(userId), sessionKey);
        return !isOnline(userId);
    }

    private static String key(UUID userId) {
        return "presence:u:" + userId;
    }
}
