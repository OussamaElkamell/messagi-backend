package com.universal.messenger.realtime;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends real-time events to users and topics across every backend instance.
 * <p>
 * Events go through a Redis pub/sub channel; each instance delivers them to the WebSocket
 * sessions it holds (see {@code RedisEventRelay}). Inside a transaction, publishing is
 * deferred until after commit, so clients are never told about data that was rolled back:
 * persist first, broadcast second.
 */
@Service
public class RealtimePublisher {

    public static final String CHANNEL = "rt:events";
    public static final String USER_QUEUE = "/queue/events";

    private static final Logger log = LoggerFactory.getLogger(RealtimePublisher.class);

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final LocalDelivery local;

    RealtimePublisher(StringRedisTemplate redis, JsonMapper json, LocalDelivery local) {
        this.redis = redis;
        this.json = json;
        this.local = local;
    }

    /** Sends {@code event} to every WebSocket session of each user. */
    public void toUsers(Collection<UUID> userIds, String type, Object data) {
        if (userIds.isEmpty()) {
            return;
        }
        publish(new Envelope(userIds.stream().map(UUID::toString).distinct().toList(), null, new RealtimeEvent(type, data)));
    }

    /** Sends {@code event} to a broker topic such as {@code /topic/org.<id>.presence}. */
    public void toTopic(String destination, String type, Object data) {
        publish(new Envelope(List.of(), destination, new RealtimeEvent(type, data)));
    }

    private void publish(Envelope envelope) {
        String payload = json.writeValueAsString(envelope);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send(payload);
                }
            });
        } else {
            send(payload);
        }
    }

    private void send(String payload) {
        try {
            redis.convertAndSend(CHANNEL, payload);
        } catch (RuntimeException e) {
            // Redis down: still reach the users connected to this instance. Clients resync on reconnect.
            log.warn("Realtime relay unavailable, delivering locally only: {}", e.getMessage());
            local.deliver(payload);
        }
    }

    /** Wire format on the Redis channel. */
    public record Envelope(List<String> users, String topic, RealtimeEvent event) {
    }

    /** Delivers a relayed envelope to the sessions of this instance. */
    public interface LocalDelivery {
        void deliver(String envelopeJson);
    }
}
