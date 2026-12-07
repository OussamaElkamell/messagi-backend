package com.universal.messenger.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.universal.messenger.support.IntegrationTest;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.converter.AbstractMessageConverter;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import tools.jackson.databind.JsonNode;

/** One-to-one calls: REST call control, live state events, signalling relay over STOMP, history. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CallIntegrationTest extends IntegrationTest {

    private static final String ALICE_TAB = "alice-tab-0001";
    private static final String BOB_TAB = "bob-tab-00001";

    @LocalServerPort
    int port;

    private final List<StompSession> sessions = new ArrayList<>();

    @AfterEach
    void disconnect() {
        sessions.forEach(s -> {
            if (s.isConnected()) {
                s.disconnect();
            }
        });
    }

    // ------------------------------------------------------------------ fixtures

    private record Dm(UUID org, UUID id) {
    }

    private Dm dm(Session a, Session b) throws Exception {
        UUID org = UUID.fromString(body(mvc.perform(post("/api/v1/organizations").header("Authorization", a.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("name", "Calls"))))
                .andExpect(status().isCreated()).andReturn()).get("data").get("id").asString());
        addMember(org, b);
        UUID id = UUID.fromString(body(mvc.perform(post("/api/v1/organizations/" + org + "/conversations")
                .header("Authorization", a.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(toJson(Map.of("type", "DIRECT", "userIds", List.of(b.userId())))))
                .andExpect(status().isCreated()).andReturn()).get("data").get("id").asString());
        return new Dm(org, id);
    }

    private void addMember(UUID org, Session s) {
        jdbc.update("""
                insert into organization_members (id, organization_id, user_id, role, created_at, updated_at, version)
                values (?, ?, ?, 'AGENT', now(), now(), 0)""", UUID.randomUUID(), org, s.userId());
    }

    private MvcResult call(Session caller, UUID conversationId, String kind, int expected) throws Exception {
        return mvc.perform(post("/api/v1/conversations/" + conversationId + "/calls").header("Authorization", caller.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("kind", kind, "device", ALICE_TAB))))
                .andExpect(status().is(expected)).andReturn();
    }

    private UUID startCall(Session caller, UUID conversationId, String kind) throws Exception {
        return UUID.fromString(body(call(caller, conversationId, kind, 201)).get("data").get("id").asString());
    }

    private JsonNode accept(Session callee, UUID callId, int expected) throws Exception {
        return body(mvc.perform(post("/api/v1/calls/" + callId + "/accept").header("Authorization", callee.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("device", BOB_TAB))))
                .andExpect(status().is(expected)).andReturn());
    }

    private JsonNode end(Session s, UUID callId) throws Exception {
        return body(mvc.perform(post("/api/v1/calls/" + callId + "/end").header("Authorization", s.bearer()))
                .andExpect(status().isOk()).andReturn()).get("data");
    }

    private JsonNode lastMessage(Session s, UUID conversationId) throws Exception {
        JsonNode list = body(mvc.perform(get("/api/v1/conversations/" + conversationId + "/messages?limit=1")
                .header("Authorization", s.bearer())).andExpect(status().isOk()).andReturn()).get("data");
        return list.get(list.size() - 1);
    }

    // ------------------------------------------------------------------ STOMP plumbing

    private StompSession connect(Session s) throws Exception {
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

    private BlockingQueue<JsonNode> events(StompSession session) throws Exception {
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

    private void signal(StompSession session, Map<String, Object> frame) {
        StompHeaders headers = new StompHeaders();
        headers.setDestination("/app/calls.signal");
        headers.setContentType(MimeTypeUtils.APPLICATION_JSON);
        session.send(headers, toJson(frame));
    }

    private static JsonNode next(BlockingQueue<JsonNode> queue, String type) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 8_000;
        while (System.currentTimeMillis() < deadline) {
            JsonNode e = queue.poll(deadline - System.currentTimeMillis(), TimeUnit.MILLISECONDS);
            if (e != null && type.equals(e.get("type").asString())) {
                return e.get("data");
            }
        }
        throw new AssertionError("No '" + type + "' event received");
    }

    private static boolean none(BlockingQueue<JsonNode> queue, String type, long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            JsonNode e = queue.poll(deadline - System.currentTimeMillis(), TimeUnit.MILLISECONDS);
            if (e != null && type.equals(e.get("type").asString())) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ tests

    @Test
    void ringAnswerSignalAndHangUp() throws Exception {
        Session alice = register("CallAlice");
        Session bob = register("CallBob");
        Dm dm = dm(alice, bob);
        StompSession aliceWs = connect(alice);
        BlockingQueue<JsonNode> aliceEvents = events(aliceWs);
        StompSession bobWs = connect(bob);
        BlockingQueue<JsonNode> bobEvents = events(bobWs);

        // Alice calls: Bob's devices ring.
        UUID callId = startCall(alice, dm.id(), "VIDEO");
        JsonNode ringing = next(bobEvents, "call.updated");
        assertThat(ringing.get("id").asString()).isEqualTo(callId.toString());
        assertThat(ringing.get("status").asString()).isEqualTo("RINGING");
        assertThat(ringing.get("kind").asString()).isEqualTo("VIDEO");
        assertThat(ringing.get("caller").get("displayName").asString()).isEqualTo("CallAlice");
        mvc.perform(get("/api/v1/calls/live").header("Authorization", bob.bearer()))
                .andExpect(jsonPath("$.data[0].id").value(callId.toString()));
        // One call at a time per person.
        assertThat(body(call(alice, dm.id(), "AUDIO", 409)).get("code").asString()).isEqualTo("already_in_call");

        // The caller can't answer their own call; Bob answers from one tab.
        accept(alice, callId, 403);
        JsonNode active = accept(bob, callId, 200).get("data");
        assertThat(active.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(active.get("calleeDevice").asString()).isEqualTo(BOB_TAB);
        assertThat(next(aliceEvents, "call.updated").get("status").asString()).isEqualTo("RINGING");
        assertThat(next(aliceEvents, "call.updated").get("status").asString()).isEqualTo("ACTIVE");
        // A second answer (another of Bob's tabs) is refused.
        assertThat(accept(bob, callId, 409).get("code").asString()).isEqualTo("call_already_answered");

        // Signalling reaches the tab that holds the call on the other side.
        signal(aliceWs, Map.of("callId", callId, "device", ALICE_TAB, "type", "offer", "sdp", "v=0 offer"));
        JsonNode offer = next(bobEvents, "call.signal");
        assertThat(offer.get("type").asString()).isEqualTo("offer");
        assertThat(offer.get("sdp").asString()).isEqualTo("v=0 offer");
        assertThat(offer.get("toDevice").asString()).isEqualTo(BOB_TAB);
        assertThat(offer.get("fromUserId").asString()).isEqualTo(alice.userId().toString());
        signal(bobWs, Map.of("callId", callId, "device", BOB_TAB, "type", "ice", "candidate", "candidate:1 1 udp 1 10.0.0.1 9 typ host",
                "sdpMid", "0", "sdpMLineIndex", 0));
        JsonNode ice = next(aliceEvents, "call.signal");
        assertThat(ice.get("candidate").asString()).startsWith("candidate:1");
        assertThat(ice.get("sdpMLineIndex").asInt()).isZero();
        assertThat(ice.get("toDevice").asString()).isEqualTo(ALICE_TAB);
        // Signals from a tab that doesn't hold the call, or of an unknown type, go nowhere.
        signal(aliceWs, Map.of("callId", callId, "device", "other-alice-tab", "type", "offer", "sdp", "x"));
        signal(aliceWs, Map.of("callId", callId, "device", ALICE_TAB, "type", "bogus", "sdp", "x"));
        assertThat(none(bobEvents, "call.signal", 800)).isTrue();

        // Hang up: both sides are told, and the call lands in the history.
        Thread.sleep(1_100);
        JsonNode ended = end(bob, callId);
        assertThat(ended.get("status").asString()).isEqualTo("ENDED");
        assertThat(ended.get("outcome").asString()).isEqualTo("COMPLETED");
        assertThat(ended.get("endedBy").asString()).isEqualTo(bob.userId().toString());
        JsonNode endedEvent = next(aliceEvents, "call.updated");
        assertThat(endedEvent.get("status").asString()).isEqualTo("ENDED");
        JsonNode line = lastMessage(alice, dm.id());
        assertThat(line.get("kind").asString()).isEqualTo("SYSTEM");
        assertThat(line.get("systemEvent").asString()).isEqualTo("call.ended");
        assertThat(line.get("systemData").get("outcome").asString()).isEqualTo("COMPLETED");
        assertThat(line.get("systemData").get("kind").asString()).isEqualTo("VIDEO");
        assertThat(line.get("systemData").get("durationSeconds").asLong()).isGreaterThanOrEqualTo(1);
        // Ending twice is harmless; signals after the end are refused.
        assertThat(end(alice, callId).get("outcome").asString()).isEqualTo("COMPLETED");
        mvc.perform(get("/api/v1/calls/live").header("Authorization", bob.bearer())).andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void declinedCanceledAndMissedCallsAreRecorded() throws Exception {
        Session alice = register("MissAlice");
        Session bob = register("MissBob");
        Dm dm = dm(alice, bob);

        UUID declined = startCall(alice, dm.id(), "AUDIO");
        assertThat(end(bob, declined).get("outcome").asString()).isEqualTo("DECLINED");
        assertThat(lastMessage(alice, dm.id()).get("systemData").get("outcome").asString()).isEqualTo("DECLINED");

        UUID canceled = startCall(alice, dm.id(), "AUDIO");
        assertThat(end(alice, canceled).get("outcome").asString()).isEqualTo("CANCELED");

        // Nobody answers: the sweeper ends the call as missed, and it counts as unread for Bob.
        UUID missed = startCall(alice, dm.id(), "VIDEO");
        jdbc.update("update calls set created_at = now() - interval '2 minutes' where id = ?", missed);
        long deadline = System.currentTimeMillis() + 10_000;
        String status = "RINGING";
        while (!"ENDED".equals(status) && System.currentTimeMillis() < deadline) {
            Thread.sleep(250);
            status = jdbc.queryForObject("select status from calls where id = ?", String.class, missed);
        }
        assertThat(status).isEqualTo("ENDED");
        assertThat(jdbc.queryForObject("select outcome from calls where id = ?", String.class, missed)).isEqualTo("MISSED");
        JsonNode line = lastMessage(bob, dm.id());
        assertThat(line.get("systemData").get("outcome").asString()).isEqualTo("MISSED");
        assertThat(line.get("systemData").get("callerId").asString()).isEqualTo(alice.userId().toString());
        mvc.perform(get("/api/v1/conversations/" + dm.id()).header("Authorization", bob.bearer()))
                .andExpect(jsonPath("$.data.unreadCount").value(2)); // canceled + missed (he declined the first himself)
        mvc.perform(get("/api/v1/conversations/" + dm.id()).header("Authorization", alice.bearer()))
                .andExpect(jsonPath("$.data.unreadCount").value(0));
    }

    @Test
    void whoCanCallWhom() throws Exception {
        Session alice = register("RuleAlice");
        Session bob = register("RuleBob");
        Session carol = register("RuleCarol");
        Session mallory = register("RuleMallory");
        Dm dm = dm(alice, bob);
        addMember(dm.org(), carol);

        // Groups: not supported. Strangers: the conversation doesn't exist for them.
        UUID group = UUID.fromString(body(mvc.perform(post("/api/v1/organizations/" + dm.org() + "/conversations")
                .header("Authorization", alice.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(toJson(Map.of("type", "GROUP", "title", "Team", "userIds", List.of(bob.userId(), carol.userId())))))
                .andExpect(status().isCreated()).andReturn()).get("data").get("id").asString());
        assertThat(body(call(alice, group, "AUDIO", 400)).get("code").asString()).isEqualTo("group_calls_unsupported");
        call(mallory, dm.id(), "AUDIO", 404);

        // Busy: Carol can't reach Bob while he's on a call with Alice.
        UUID ongoing = startCall(alice, dm.id(), "AUDIO");
        accept(bob, ongoing, 200);
        UUID carolBob = UUID.fromString(body(mvc.perform(post("/api/v1/organizations/" + dm.org() + "/conversations")
                .header("Authorization", carol.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(toJson(Map.of("type", "DIRECT", "userIds", List.of(bob.userId())))))
                .andExpect(status().isCreated()).andReturn()).get("data").get("id").asString());
        assertThat(body(call(carol, carolBob, "AUDIO", 409)).get("code").asString()).isEqualTo("callee_busy");
        // Outsiders can't see or end someone else's call.
        mvc.perform(post("/api/v1/calls/" + ongoing + "/end").header("Authorization", carol.bearer())).andExpect(status().isNotFound());
        end(alice, ongoing);

        // Blocked: no calls either way.
        mvc.perform(put("/api/v1/users/" + carol.userId() + "/block").header("Authorization", bob.bearer()))
                .andExpect(status().is2xxSuccessful());
        assertThat(body(call(carol, carolBob, "VIDEO", 403)).get("code").asString()).isEqualTo("blocked");
        // A malformed device id is rejected.
        mvc.perform(post("/api/v1/conversations/" + dm.id() + "/calls").header("Authorization", alice.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("kind", "AUDIO", "device", "x"))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void iceServersCarryShortLivedTurnCredentials() throws Exception {
        Session alice = register("IceAlice");
        JsonNode config = body(mvc.perform(get("/api/v1/calls/ice-servers").header("Authorization", alice.bearer()))
                .andExpect(status().isOk()).andReturn()).get("data");
        JsonNode servers = config.get("iceServers");
        assertThat(servers.get(0).get("urls").get(0).asString()).isEqualTo("stun:stun.example.test:3478");
        JsonNode turn = servers.get(1);
        assertThat(turn.get("urls").size()).isEqualTo(2);
        String username = turn.get("username").asString();
        assertThat(username).endsWith(":" + alice.userId());
        long expiry = Long.parseLong(username.substring(0, username.indexOf(':')));
        assertThat(expiry).isBetween(System.currentTimeMillis() / 1000 + 6 * 3600 - 60, System.currentTimeMillis() / 1000 + 6 * 3600 + 60);
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec("test-turn-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
        assertThat(turn.get("credential").asString())
                .isEqualTo(Base64.getEncoder().encodeToString(mac.doFinal(username.getBytes(StandardCharsets.UTF_8))));
        mvc.perform(get("/api/v1/calls/ice-servers")).andExpect(status().isUnauthorized());
    }
}
