package com.universal.messenger.realtime.internal;

import com.universal.messenger.organization.OrganizationAccess;
import com.universal.messenger.realtime.PresenceService;
import com.universal.messenger.realtime.RealtimePublisher;
import com.universal.messenger.user.UserService;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

/**
 * Turns WebSocket session lifecycle into presence: online when a user's first session opens,
 * offline (with last-seen) when the last one closes. Broadcasts changes to each organization
 * the user belongs to. Keeps this instance's sessions alive in Redis while they are open.
 */
@Component
@EnableScheduling
class PresenceTracker {

    private static final Logger log = LoggerFactory.getLogger(PresenceTracker.class);

    private final String instanceId = UUID.randomUUID().toString();
    private final Map<String, UUID> localSessions = new ConcurrentHashMap<>();
    private final PresenceService presence;
    private final OrganizationAccess organizations;
    private final UserService users;
    private final RealtimePublisher publisher;

    PresenceTracker(PresenceService presence, OrganizationAccess organizations, UserService users, RealtimePublisher publisher) {
        this.presence = presence;
        this.organizations = organizations;
        this.users = users;
        this.publisher = publisher;
    }

    @EventListener
    void onConnected(SessionConnectedEvent event) {
        if (!(event.getUser() instanceof StompPrincipal user)) {
            return;
        }
        String sessionId = StompHeaderAccessor.wrap(event.getMessage()).getSessionId();
        localSessions.put(sessionId, user.userId());
        try {
            if (presence.sessionUp(user.userId(), sessionKey(sessionId))) {
                broadcast(user.userId(), true, null);
            }
        } catch (RuntimeException e) {
            log.warn("Presence update failed on connect: {}", e.getMessage());
        }
    }

    @EventListener
    void onDisconnected(SessionDisconnectEvent event) {
        UUID userId = localSessions.remove(event.getSessionId());
        if (userId == null) {
            return;
        }
        try {
            if (presence.sessionDown(userId, sessionKey(event.getSessionId()))) {
                Instant lastSeen = Instant.now();
                users.touchLastSeen(userId, lastSeen);
                broadcast(userId, false, lastSeen);
            }
        } catch (RuntimeException e) {
            log.warn("Presence update failed on disconnect: {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    void keepAlive() {
        localSessions.forEach((sessionId, userId) -> {
            try {
                presence.sessionAlive(userId, sessionKey(sessionId));
            } catch (RuntimeException e) {
                log.warn("Presence keep-alive failed: {}", e.getMessage());
            }
        });
    }

    private void broadcast(UUID userId, boolean online, Instant lastSeenAt) {
        PresenceUpdate update = new PresenceUpdate(userId, online, lastSeenAt);
        for (UUID orgId : organizations.organizationIdsOf(userId)) {
            publisher.toTopic("/topic/org." + orgId + ".presence", "presence", update);
        }
    }

    private String sessionKey(String sessionId) {
        return instanceId + ":" + sessionId;
    }

    record PresenceUpdate(UUID userId, boolean online, Instant lastSeenAt) {
    }
}
