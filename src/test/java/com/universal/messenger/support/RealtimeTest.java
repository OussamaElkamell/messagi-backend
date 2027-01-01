package com.universal.messenger.support;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.converter.AbstractMessageConverter;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import tools.jackson.databind.JsonNode;

/** For tests that also listen to, or send over, the WebSocket. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class RealtimeTest extends IntegrationTest {

    @LocalServerPort
    protected int port;

    private final List<StompSession> sessions = new ArrayList<>();

    @AfterEach
    void disconnect() {
        sessions.forEach(s -> {
            if (s.isConnected()) {
                s.disconnect();
            }
        });
    }

    protected StompSession connect(Session s) throws Exception {
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new AbstractMessageConverter(MimeTypeUtils.APPLICATION_JSON, MimeTypeUtils.TEXT_PLAIN) {
            @Override
            protected boolean supports(Class<?> clazz) {
                return String.class == clazz;
            }

            @Override
            protected Object convertFromInternal(Message<?> message, Class<?> targetClass, Object hint) {
                Object payload = message.getPayload();
                return payload instanceof byte[] bytes ? new String(bytes, StandardCharsets.UTF_8) : payload.toString();
            }

            @Override
            protected Object convertToInternal(Object payload, MessageHeaders headers, Object hint) {
                return ((String) payload).getBytes(StandardCharsets.UTF_8);
            }
        });
        WebSocketHttpHeaders http = new WebSocketHttpHeaders();
        http.setOrigin(ORIGIN);
        StompHeaders connect = new StompHeaders();
        connect.add("Authorization", s.bearer());
        StompSession session = client.connectAsync("ws://localhost:" + port + "/ws", http, connect,
                new StompSessionHandlerAdapter() {
                    @Override
                    public void handleException(StompSession x, StompCommand c, StompHeaders h, byte[] p, Throwable e) {
                    }
                }).get(5, TimeUnit.SECONDS);
        sessions.add(session);
        return session;
    }

    protected BlockingQueue<JsonNode> events(StompSession session) throws Exception {
        BlockingQueue<JsonNode> queue = new LinkedBlockingQueue<>();
        session.subscribe("/user/queue/events", new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return String.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                queue.add(json.readTree((String) payload));
            }
        });
        Thread.sleep(150);
        return queue;
    }

    protected void send(StompSession session, String destination, Map<String, Object> frame) {
        StompHeaders headers = new StompHeaders();
        headers.setDestination(destination);
        headers.setContentType(MimeTypeUtils.APPLICATION_JSON);
        session.send(headers, toJson(frame));
    }

    protected static JsonNode next(BlockingQueue<JsonNode> queue, String type) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 8_000;
        while (System.currentTimeMillis() < deadline) {
            JsonNode e = queue.poll(deadline - System.currentTimeMillis(), TimeUnit.MILLISECONDS);
            if (e != null && type.equals(e.get("type").asString())) {
                return e.get("data");
            }
        }
        throw new AssertionError("No '" + type + "' event received");
    }

    protected static boolean none(BlockingQueue<JsonNode> queue, String type, long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            JsonNode e = queue.poll(deadline - System.currentTimeMillis(), TimeUnit.MILLISECONDS);
            if (e != null && type.equals(e.get("type").asString())) {
                return false;
            }
        }
        return true;
    }
}
