package com.universal.messenger.realtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.universal.messenger.support.IntegrationTest;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import java.nio.charset.StandardCharsets;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.converter.AbstractMessageConverter;
import org.springframework.util.MimeTypeUtils;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import tools.jackson.databind.JsonNode;

/** Real WebSocket connections (STOMP) against the running server. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RealtimeIntegrationTest extends IntegrationTest {

    @LocalServerPort
    int port;

    private final List<StompSession> sessions = new java.util.ArrayList<>();

    @AfterEach
    void disconnect() {
        sessions.forEach(s -> {
            if (s.isConnected()) {
                s.disconnect();
            }
        });
    }

    private StompSession connect(String bearer) throws Exception {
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
        if (bearer != null) {
            connect.add("Authorization", bearer);
        }
        CompletableFuture<StompSession> future = client.connectAsync("ws://localhost:" + port + "/ws", http, connect,
                new StompSessionHandlerAdapter() {
                    @Override
                    public void handleException(StompSession s, StompCommand c, StompHeaders h, byte[] p, Throwable e) {
                    }
                });
        StompSession session = future.get(5, TimeUnit.SECONDS);
        sessions.add(session);
        return session;
    }

    private BlockingQueue<JsonNode> subscribe(StompSession session, String destination) throws Exception {
        BlockingQueue<JsonNode> queue = new LinkedBlockingQueue<>();
        session.subscribe(destination, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return String.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                queue.add(json.readTree((String) payload));
            }
        });
        Thread.sleep(150); // let the SUBSCRIBE reach the broker before events are produced
        return queue;
    }

    private void send(StompSession session, String destination, String jsonBody) {
        StompHeaders headers = new StompHeaders();
        headers.setDestination(destination);
        headers.setContentType(MimeTypeUtils.APPLICATION_JSON);
        session.send(headers, jsonBody);
    }

    /** Next event of a type, skipping others (e.g. conversation.updated notices). */
    private JsonNode next(BlockingQueue<JsonNode> queue, String type) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline) {
            JsonNode e = queue.poll(deadline - System.currentTimeMillis(), TimeUnit.MILLISECONDS);
            if (e != null && type.equals(e.get("type").asString())) {
                return e.get("data");
            }
        }
        throw new AssertionError("No '" + type + "' event received");
    }

    private UUID setUpDm(Session alice, Session bob, UUID[] orgOut) throws Exception {
        UUID org = UUID.fromString(body(mvc.perform(post("/api/v1/organizations").header("Authorization", alice.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("name", "Live"))))
                .andExpect(status().isCreated()).andReturn()).get("data").get("id").asString());
        jdbc.update("""
                insert into organization_members (id, organization_id, user_id, role, created_at, updated_at, version)
                values (?, ?, ?, 'AGENT', now(), now(), 0)""", UUID.randomUUID(), org, bob.userId());
        orgOut[0] = org;
        return UUID.fromString(body(mvc.perform(post("/api/v1/organizations/" + org + "/conversations")
                .header("Authorization", alice.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(toJson(Map.of("type", "DIRECT", "userIds", List.of(bob.userId())))))
                .andExpect(status().isCreated()).andReturn()).get("data").get("id").asString());
    }

    @Test
    void messagesTypingReceiptsAndPresenceArriveLive() throws Exception {
        Session alice = register("LiveAlice");
        Session bob = register("LiveBob");
        UUID[] org = new UUID[1];
        UUID dm = setUpDm(alice, bob, org);

        StompSession bobWs = connect(bob.bearer());
        BlockingQueue<JsonNode> bobEvents = subscribe(bobWs, "/user/queue/events");
        BlockingQueue<JsonNode> bobPresence = subscribe(bobWs, "/topic/org." + org[0] + ".presence");

        // Alice comes online: Bob sees it on the organization's presence topic.
        StompSession aliceWs = connect(alice.bearer());
        BlockingQueue<JsonNode> aliceEvents = subscribe(aliceWs, "/user/queue/events");
        JsonNode online = next(bobPresence, "presence");
        assertThat(online.get("userId").asString()).isEqualTo(alice.userId().toString());
        assertThat(online.get("online").asBoolean()).isTrue();
        mvc.perform(get("/api/v1/organizations/" + org[0] + "/presence?userIds=" + alice.userId())
                        .header("Authorization", bob.bearer()))
                .andExpect(jsonPath("$.data[0].online").value(true));

        // A message sent over REST is pushed to the recipient.
        mvc.perform(post("/api/v1/conversations/" + dm + "/messages").header("Authorization", alice.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("clientMessageId", "live-00001", "body", "Are you there?"))))
                .andExpect(status().isCreated());
        JsonNode created = next(bobEvents, "message.created");
        assertThat(created.get("body").asString()).isEqualTo("Are you there?");
        assertThat(created.get("conversationId").asString()).isEqualTo(dm.toString());
        // ...and echoed to the sender's other devices.
        assertThat(next(aliceEvents, "message.created").get("clientMessageId").asString()).isEqualTo("live-00001");

        // Typing goes over the socket and reaches only the other participant.
        send(bobWs, "/app/conversations.typing", "{\"conversationId\":\"" + dm + "\",\"typing\":true}");
        JsonNode typing = next(aliceEvents, "typing");
        assertThat(typing.get("userId").asString()).isEqualTo(bob.userId().toString());
        assertThat(typing.get("typing").asBoolean()).isTrue();

        // Delivery acknowledgement over the socket, then a read receipt over REST: Alice sees both.
        send(bobWs, "/app/conversations.delivered", "{\"receipts\":[{\"conversationId\":\"" + dm + "\",\"seq\":1}]}");
        JsonNode delivered = next(aliceEvents, "receipt.updated");
        assertThat(delivered.get("lastDeliveredSeq").asLong()).isEqualTo(1);
        assertThat(delivered.get("lastReadSeq").asLong()).isZero();
        mvc.perform(post("/api/v1/conversations/" + dm + "/read").header("Authorization", bob.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("seq", 1)))).andExpect(status().isOk());
        assertThat(next(aliceEvents, "receipt.updated").get("lastReadSeq").asLong()).isEqualTo(1);

        // Alice disconnects: offline with a last-seen time.
        aliceWs.disconnect();
        JsonNode offline = next(bobPresence, "presence");
        assertThat(offline.get("online").asBoolean()).isFalse();
        assertThat(offline.get("lastSeenAt").isNull()).isFalse();
    }

    @Test
    void connectionsAndSubscriptionsAreAuthorized() throws Exception {
        // No token, or a bogus one: the CONNECT is refused.
        assertThatThrownBy(() -> connect(null)).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> connect("Bearer not-a-token")).isInstanceOf(Exception.class);

        Session alice = register("SubAlice");
        Session bob = register("SubBob");
        Session mallory = register("SubMallory");
        UUID[] org = new UUID[1];
        UUID dm = setUpDm(alice, bob, org);

        // Mallory can't listen to another organization's presence, nor type into its conversations.
        StompSession malloryWs = connect(mallory.bearer());
        subscribe(malloryWs, "/topic/org." + org[0] + ".presence");
        // The server answers a refused SUBSCRIBE with an ERROR frame and closes the session.
        long deadline = System.currentTimeMillis() + 3_000;
        while (malloryWs.isConnected() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(malloryWs.isConnected()).isFalse();

        StompSession aliceWs = connect(alice.bearer());
        BlockingQueue<JsonNode> aliceEvents = subscribe(aliceWs, "/user/queue/events");
        StompSession mallory2 = connect(mallory.bearer());
        send(mallory2, "/app/conversations.typing", "{\"conversationId\":\"" + dm + "\",\"typing\":true}");
        assertThat(aliceEvents.poll(1, TimeUnit.SECONDS)).isNull();
    }
}
