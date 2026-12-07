package com.universal.messenger.realtime.internal;

import com.universal.messenger.realtime.RealtimePublisher;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Receives relayed events from Redis on every instance and hands them to the local STOMP broker. */
@Configuration
class RedisEventRelay implements MessageListener, RealtimePublisher.LocalDelivery {

    private static final Logger log = LoggerFactory.getLogger(RedisEventRelay.class);

    private final SimpMessagingTemplate messaging;
    private final JsonMapper json;

    RedisEventRelay(@Lazy SimpMessagingTemplate messaging, JsonMapper json) {
        this.messaging = messaging;
        this.json = json;
    }

    @Bean
    RedisMessageListenerContainer realtimeRelayContainer(RedisConnectionFactory connectionFactory) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(this, new ChannelTopic(RealtimePublisher.CHANNEL));
        return container;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        deliver(new String(message.getBody(), StandardCharsets.UTF_8));
    }

    @Override
    public void deliver(String envelopeJson) {
        try {
            JsonNode envelope = json.readTree(envelopeJson);
            JsonNode event = envelope.get("event");
            JsonNode topic = envelope.get("topic");
            if (topic != null && !topic.isNull()) {
                messaging.convertAndSend(topic.asString(), event);
            }
            for (JsonNode user : envelope.get("users")) {
                messaging.convertAndSendToUser(user.asString(), RealtimePublisher.USER_QUEUE, event);
            }
        } catch (RuntimeException e) {
            log.warn("Dropping malformed realtime envelope: {}", e.getMessage());
        }
    }
}
