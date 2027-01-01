package com.universal.messenger.push;

import com.universal.messenger.auth.SessionRegistry;
import com.universal.messenger.push.internal.PushPreferencesStore;
import com.universal.messenger.push.internal.PushSubscription;
import com.universal.messenger.push.internal.PushSubscriptionStore;
import com.universal.messenger.push.internal.WebPushSender;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.stereotype.Service;

/** Sends notifications to every device of a user that asked for them and is still signed in. Never blocks or throws. */
@Service
public class PushService {

    private static final Logger log = LoggerFactory.getLogger(PushService.class);

    private final PushSubscriptionStore subscriptions;
    private final PushPreferencesStore preferences;
    private final SessionRegistry sessions;
    private final WebPushSender sender;
    /** Bounded: when push services are slow, new notifications are dropped rather than piling up. */
    private final ExecutorService executor = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(2_000),
            daemon("push-"),
            (task, pool) -> log.warn("Push queue is full: a notification was dropped"));

    PushService(PushSubscriptionStore subscriptions, PushPreferencesStore preferences, SessionRegistry sessions, WebPushSender sender) {
        this.subscriptions = subscriptions;
        this.preferences = preferences;
        this.sessions = sessions;
        this.sender = sender;
    }

    /** What each of these people wants to be told about. */
    public Map<UUID, PushPreferences> preferences(Collection<UUID> userIds) {
        return preferences.find(userIds);
    }

    public void send(Collection<UUID> userIds, PushMessage message) {
        List<UUID> recipients = List.copyOf(userIds);
        if (!recipients.isEmpty()) {
            executor.execute(() -> deliver(recipients, null, message));
        }
    }

    /** Only to the device of one session (e.g. a test notification). */
    public void sendToSession(UUID userId, UUID sessionId, PushMessage message) {
        executor.execute(() -> deliver(List.of(userId), sessionId, message));
    }

    private void deliver(List<UUID> userIds, UUID onlySession, PushMessage message) {
        try {
            List<PushSubscription> found = subscriptions.findByUsers(userIds).stream()
                    .filter(s -> onlySession == null || onlySession.equals(s.sessionId())).toList();
            if (found.isEmpty()) {
                return;
            }
            Set<UUID> active = sessions.activeAmong(found.stream().map(PushSubscription::sessionId).collect(Collectors.toSet()));
            List<UUID> ended = new ArrayList<>();
            for (PushSubscription s : found) {
                if (active.contains(s.sessionId())) {
                    executor.execute(() -> sender.send(s, message));
                } else {
                    ended.add(s.id());
                }
            }
            subscriptions.delete(ended);
        } catch (RuntimeException e) {
            log.warn("Could not send push notifications: {}", e.getMessage());
        }
    }

    private static ThreadFactory daemon(String prefix) {
        CustomizableThreadFactory factory = new CustomizableThreadFactory(prefix);
        factory.setDaemon(true);
        return factory;
    }

    @PreDestroy
    void stop() {
        executor.shutdown();
    }
}
