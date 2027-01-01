package com.universal.messenger.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.universal.messenger.push.internal.FakeDevice;
import com.universal.messenger.push.internal.PushTransport;
import com.universal.messenger.support.IntegrationTest;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;

/** From a message or call to what a closed phone receives, with only the push service itself faked. */
class PushIntegrationTest extends IntegrationTest {

    private record Sent(URI endpoint, Map<String, String> headers, byte[] body) {
    }

    @MockitoBean
    PushTransport transport;

    private final BlockingQueue<Sent> sent = new LinkedBlockingQueue<>();
    private final Set<String> mine = ConcurrentHashMap.newKeySet();
    private volatile int answer = 201;
    private Session alice;
    private Session bob;
    private FakeDevice phone;
    private UUID org;
    private UUID chat;

    @BeforeEach
    void setUp() throws Exception {
        when(transport.post(any(), any(), any())).thenAnswer(call -> {
            Sent push = new Sent(call.getArgument(0), call.getArgument(1), call.getArgument(2));
            // Calls started by other tests may still be ringing their own phones.
            if (mine.contains(push.endpoint().toString())) {
                sent.add(push);
            }
            return answer;
        });
        alice = register("Alice");
        bob = register("Bob");
        phone = new FakeDevice();
        org = id(send(alice, "/api/v1/organizations", Map.of("name", "Push"), 201));
        jdbc.update("""
                insert into organization_members (id, organization_id, user_id, role, created_at, updated_at, version)
                values (?, ?, ?, 'AGENT', now(), now(), 0)""", UUID.randomUUID(), org, bob.userId());
        chat = id(send(alice, "/api/v1/organizations/" + org + "/conversations",
                Map.of("type", "DIRECT", "userIds", List.of(bob.userId())), 201));
        subscribe(bob, phone, 204);
    }

    @Test
    void aMessageReachesAClosedPhoneEncryptedAndSigned() throws Exception {
        message("Hello Bob");
        Sent push = next();
        assertThat(push.endpoint()).hasToString(phone.endpoint);
        assertThat(push.headers()).containsEntry("Content-Encoding", "aes128gcm").containsEntry("Urgency", "high");
        assertThat(push.headers().get("Authorization")).startsWith("vapid t=").endsWith("k=" + publicKey());
        JsonNode shown = json.readTree(phone.decrypt(push.body()));
        assertThat(shown.get("type").asString()).isEqualTo("message");
        assertThat(shown.get("title").asString()).isEqualTo("Alice");
        assertThat(shown.get("body").asString()).isEqualTo("Hello Bob");
        assertThat(shown.get("url").asString()).isEqualTo("/app/" + org + "/messages/" + chat);
        nothingMore();
    }

    @Test
    void messagesAlreadyReadOrInMutedChatsStayQuiet() throws Exception {
        long seq = message("Read at once").get("seq").asLong();
        mvc.perform(post("/api/v1/conversations/" + chat + "/read").header("Authorization", bob.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("seq", seq)))).andExpect(status().is2xxSuccessful());
        nothingMore();
        jdbc.update("update conversation_participants set muted = true where conversation_id = ? and user_id = ?", chat, bob.userId());
        message("Muted");
        nothingMore();
    }

    @Test
    void peopleChooseWhatTheyAreToldAbout() throws Exception {
        want(true, true, false);
        message("Secret plan");
        assertThat(json.readTree(phone.decrypt(next().body())).get("body").asString()).isEqualTo("New message");
        want(false, true, true);
        message("Not now");
        nothingMore();
        want(true, false, true);
        startCall();
        nothingMore();
        message("Still here");
        assertThat(json.readTree(phone.decrypt(next().body())).get("body").asString()).isEqualTo("Still here");
    }

    private void want(boolean direct, boolean calls, boolean preview) throws Exception {
        mvc.perform(put("/api/v1/push/preferences")
                .header("Authorization", bob.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(toJson(Map.of("directMessages", direct, "groupMessages", true, "calls", calls, "showPreview", preview))))
                .andExpect(status().isOk());
    }

    @Test
    void aCallKeepsAlertingUntilItIsAnswered() throws Exception {
        UUID call = startCall();
        for (int i = 0; i < 2; i++) {
            Sent ring = next();
            assertThat(ring.headers()).containsEntry("TTL", "45").containsKey("Topic");
            JsonNode shown = json.readTree(phone.decrypt(ring.body()));
            assertThat(shown.get("type").asString()).isEqualTo("call");
            assertThat(shown.get("body").asString()).isEqualTo("Incoming video call");
        }
        send(bob, "/api/v1/calls/" + call + "/accept", Map.of("device", "bob-tab-00001"), 200);
        assertThat(nextOfOtherType("call")).isEqualTo("call-closed");
        nothingMore();
    }

    @Test
    void anUnansweredCallBecomesAMissedCall() throws Exception {
        UUID call = startCall();
        next();
        send(alice, "/api/v1/calls/" + call + "/end", Map.of(), 200);
        assertThat(nextOfOtherType("call")).isEqualTo("call-missed");
    }

    @Test
    void aSignedOutDeviceReceivesNothing() throws Exception {
        String session = body(mvc.perform(get("/api/v1/auth/sessions").header("Authorization", bob.bearer()).cookie(bob.cookie()))
                .andExpect(status().isOk()).andReturn()).get("data").get(0).get("id").asString();
        mvc.perform(delete("/api/v1/auth/sessions/" + session).header("Authorization", bob.bearer()))
                .andExpect(status().isNoContent());
        message("Secret");
        nothingMore();
        assertThat(devicesOfBob()).isZero();
    }

    @Test
    void turningNotificationsOffStopsThem() throws Exception {
        send(bob, "/api/v1/push/subscriptions/remove", Map.of("endpoint", phone.endpoint), 204);
        message("Off");
        nothingMore();
    }

    @Test
    void anUninstalledDeviceIsForgotten() throws Exception {
        answer = 410;
        message("Anyone there?");
        next();
        for (int i = 0; i < 20 && devicesOfBob() > 0; i++) {
            Thread.sleep(50);
        }
        assertThat(devicesOfBob()).isZero();
    }

    @Test
    void aSharedPhoneFollowsWhoeverSignedInLast() throws Exception {
        subscribe(alice, phone, 204);
        message("For Bob only");
        nothingMore();
        assertThat(devicesOfBob()).isZero();
    }

    @Test
    void onlyAcceptsRealPushAddressesFromSignedInUsers() throws Exception {
        mvc.perform(post("/api/v1/push/subscriptions").header("Authorization", bob.bearer()).contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("endpoint", "https://10.0.0.1/admin", "keys", Map.of("p256dh", phone.p256dh(), "auth", phone.auth())))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_subscription"));
        mvc.perform(post("/api/v1/push/test")).andExpect(status().isUnauthorized());
    }

    @Test
    void theTestNotificationGoesToThisDeviceOnly() throws Exception {
        Session laptop = Session.from(mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(toJson(Map.of("email", bob.email(), "password", PASSWORD)))).andExpect(status().isOk()).andReturn(), json);
        FakeDevice other = new FakeDevice();
        subscribe(laptop, other, 204);
        send(laptop, "/api/v1/push/test", Map.of(), 202);
        assertThat(next().endpoint()).hasToString(other.endpoint);
        nothingMore();
    }

    @Test
    void aGroupCallRingsUntilJoined() throws Exception {
        UUID org = jdbc.queryForObject("select organization_id from conversations where id = ?", UUID.class, chat);
        UUID group = id(send(alice, "/api/v1/organizations/" + org + "/conversations",
                Map.of("type", "GROUP", "title", "Team", "userIds", List.of(bob.userId())), 201));
        for (Sent left = sent.poll(800, TimeUnit.MILLISECONDS); left != null; left = sent.poll(800, TimeUnit.MILLISECONDS)) {
            // "Alice created the group" may notify first
        }
        UUID call = id(send(alice, "/api/v1/conversations/" + group + "/group-calls", Map.of("kind", "VIDEO", "device", "alice-tab-0001"), 200));
        for (int i = 0; i < 2; i++) {
            JsonNode shown = json.readTree(phone.decrypt(next().body()));
            assertThat(shown.get("type").asString()).isEqualTo("call");
            assertThat(shown.get("title").asString()).isEqualTo("Team");
            assertThat(shown.get("body").asString()).endsWith("started a video call");
            assertThat(shown.get("tag").asString()).isEqualTo("group-call:" + call);
        }
        send(bob, "/api/v1/group-calls/" + call + "/join", Map.of("device", "bob-tab-00001"), 200);
        assertThat(nextOfOtherType("call")).isEqualTo("call-closed");
        nothingMore();
    }

    // ------------------------------------------------------------------ helpers

    private JsonNode send(Session who, String path, Object content, int expected) throws Exception {
        String text = mvc.perform(post(path).header("Authorization", who.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(toJson(content))).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return text.isEmpty() ? null : json.readTree(text).get("data");
    }

    private static UUID id(JsonNode data) {
        return UUID.fromString(data.get("id").asString());
    }

    private JsonNode message(String text) throws Exception {
        return send(alice, "/api/v1/conversations/" + chat + "/messages", Map.of("body", text), 201);
    }

    private UUID startCall() throws Exception {
        return id(send(alice, "/api/v1/conversations/" + chat + "/calls", Map.of("kind", "VIDEO", "device", "alice-tab-0001"), 201));
    }

    private void subscribe(Session who, FakeDevice device, int expected) throws Exception {
        mine.add(device.endpoint);
        send(who, "/api/v1/push/subscriptions", Map.of("endpoint", device.endpoint,
                "keys", Map.of("p256dh", device.p256dh(), "auth", device.auth())), expected);
    }

    private String publicKey() throws Exception {
        return body(mvc.perform(get("/api/v1/push/public-key").header("Authorization", bob.bearer())).andReturn())
                .get("data").get("publicKey").asString();
    }

    private int devicesOfBob() {
        return jdbc.queryForObject("select count(*) from push_subscriptions where user_id = ?", Integer.class, bob.userId());
    }

    private Sent next() throws Exception {
        Sent push = sent.poll(5, TimeUnit.SECONDS);
        assertThat(push).as("a push notification").isNotNull();
        return push;
    }

    private String nextOfOtherType(String skipped) throws Exception {
        for (int i = 0; i < 5; i++) {
            String type = json.readTree(phone.decrypt(next().body())).get("type").asString();
            if (!type.equals(skipped)) {
                return type;
            }
        }
        throw new AssertionError("Only '" + skipped + "' notifications arrived");
    }

    private void nothingMore() throws Exception {
        assertThat(sent.poll(1_300, TimeUnit.MILLISECONDS)).isNull();
    }
}
