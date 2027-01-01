package com.universal.messenger.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.universal.messenger.support.IntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

/** Reactions, pins, forwarding, voice messages and search, including who must be kept out. */
class MessageExtrasIntegrationTest extends IntegrationTest {

    private static final byte[] OGG = "OggS-a-short-recording".getBytes();

    private Session alice;
    private Session bob;
    private Session carol;
    private Session outsider;
    private UUID org;
    private UUID direct;
    private UUID group;

    @BeforeEach
    void setUp() throws Exception {
        alice = register("Alice");
        bob = register("Bob");
        carol = register("Carol");
        outsider = register("Outsider");
        org = id(call(alice, HttpMethod.POST, "/organizations", Map.of("name", "Extras"), 201));
        join(org, bob);
        join(org, carol);
        direct = open(alice, org, bob);
        group = id(call(alice, HttpMethod.POST, "/organizations/" + org + "/conversations",
                Map.of("type", "GROUP", "title", "Team", "userIds", List.of(bob.userId(), carol.userId())), 201));
    }

    // ------------------------------------------------------------------ reactions

    @Test
    void eachPersonHasOneReactionThatTheyCanChangeAndTakeBack() throws Exception {
        String message = text(alice, group, "Lunch?");
        String url = in(group, message) + "/reaction";
        call(bob, HttpMethod.PUT, url, Map.of("emoji", "👍"), 200);
        JsonNode both = call(carol, HttpMethod.PUT, url, Map.of("emoji", "👍"), 200);
        assertThat(both.get("reactions").size()).isEqualTo(1);
        assertThat(both.get("reactions").get(0).get("users").size()).isEqualTo(2);

        call(bob, HttpMethod.PUT, url, Map.of("emoji", "❤️"), 200);
        JsonNode seen = history(alice, group).get(1);
        assertThat(emojis(seen)).containsExactly("👍", "❤️");
        assertThat(seen.get("reactions").get(1).get("users").get(0).get("displayName").asString()).isEqualTo("Bob");

        call(bob, HttpMethod.DELETE, url, null, 200);
        assertThat(emojis(history(alice, group).get(1))).containsExactly("👍");
    }

    @Test
    void aReactionIsAnEmojiFromSomeoneInTheConversation() throws Exception {
        String url = in(direct, text(alice, direct, "Hi")) + "/reaction";
        for (String bad : List.of("ok", "👍 hello", "<b>", "1")) {
            call(bob, HttpMethod.PUT, url, Map.of("emoji", bad), 400);
        }
        for (String good : List.of("👍🏽", "👨‍👩‍👧", "🇹🇳", "✅")) {
            call(bob, HttpMethod.PUT, url, Map.of("emoji", good), 200);
        }
        call(carol, HttpMethod.PUT, url, Map.of("emoji", "👍"), 404);
        call(outsider, HttpMethod.PUT, url, Map.of("emoji", "👍"), 404);

        mvc.perform(put("/api/v1/users/" + alice.userId() + "/block").header("Authorization", bob.bearer()))
                .andExpect(status().isNoContent());
        call(alice, HttpMethod.PUT, url, Map.of("emoji", "👍"), 403);
    }

    @Test
    void deletingAMessageRemovesItsReactionsAndPin() throws Exception {
        String message = text(alice, direct, "Oops");
        call(bob, HttpMethod.PUT, in(direct, message) + "/reaction", Map.of("emoji", "😮"), 200);
        call(bob, HttpMethod.PUT, in(direct, message) + "/pin", null, 200);
        JsonNode gone = call(alice, HttpMethod.DELETE, in(direct, message), null, 200);
        assertThat(gone.get("reactions").size()).isZero();
        assertThat(gone.has("pinnedAt")).isFalse();
        assertThat(call(bob, HttpMethod.GET, "/conversations/" + direct + "/messages/pinned", null, 200).size()).isZero();
        call(bob, HttpMethod.PUT, in(direct, message) + "/reaction", Map.of("emoji", "👍"), 409);
        call(bob, HttpMethod.PUT, in(direct, message) + "/pin", null, 409);
    }

    // ------------------------------------------------------------------ pins

    @Test
    void anyoneInTheConversationPinsForEveryone() throws Exception {
        String first = text(alice, group, "Address");
        String second = text(alice, group, "Wifi code");
        assertThat(call(bob, HttpMethod.PUT, in(group, first) + "/pin", null, 200).has("pinnedAt")).isTrue();
        call(carol, HttpMethod.PUT, in(group, second) + "/pin", null, 200);
        String pins = "/conversations/" + group + "/messages/pinned";
        JsonNode list = call(alice, HttpMethod.GET, pins, null, 200);
        assertThat(list.size()).isEqualTo(2);
        assertThat(list.get(0).get("body").asString()).isEqualTo("Wifi code");
        call(alice, HttpMethod.DELETE, in(group, second) + "/pin", null, 200);
        assertThat(call(bob, HttpMethod.GET, pins, null, 200).size()).isEqualTo(1);
        call(outsider, HttpMethod.GET, pins, null, 404);
        call(outsider, HttpMethod.PUT, in(group, first) + "/pin", null, 404);
        // A message of another conversation can't be reached through this one.
        call(alice, HttpMethod.PUT, in(direct, first) + "/pin", null, 404);
    }

    // ------------------------------------------------------------------ forwarding

    @Test
    void forwardingCopiesTextAndFilesOnce() throws Exception {
        String file = upload(alice, direct, null);
        String message = call(alice, HttpMethod.POST, "/conversations/" + direct + "/messages",
                Map.of("clientMessageId", "file-" + UUID.randomUUID(), "body", "Listen", "attachmentIds", List.of(file)), 201)
                .get("id").asString();
        Map<String, Object> request = Map.of("targets", List.of(Map.of("conversationId", group, "clientMessageId", "fwd-0000-" + group)));
        JsonNode sent = call(bob, HttpMethod.POST, in(direct, message) + "/forward", request, 201).get(0);
        assertThat(sent.get("forwarded").asBoolean()).isTrue();
        assertThat(sent.get("body").asString()).isEqualTo("Listen");
        assertThat(sent.get("sender").get("displayName").asString()).isEqualTo("Bob");

        // A retry sends nothing more, and the copy survives the original.
        call(bob, HttpMethod.POST, in(direct, message) + "/forward", request, 201);
        assertThat(history(carol, group).size()).isEqualTo(2);
        call(alice, HttpMethod.DELETE, in(direct, message), null, 200);
        String url = history(carol, group).get(1).get("attachments").get(0).get("url").asString();
        mvc.perform(get(url)).andExpect(status().isOk()).andExpect(content().bytes(OGG));
    }

    @Test
    void forwardingNeverLeavesTheOrganizationAndIsAllOrNothing() throws Exception {
        UUID otherOrg = id(call(alice, HttpMethod.POST, "/organizations", Map.of("name", "Elsewhere"), 201));
        join(otherOrg, outsider);
        UUID elsewhere = open(alice, otherOrg, outsider);
        String message = text(alice, direct, "Confidential");
        call(alice, HttpMethod.POST, in(direct, message) + "/forward", targets(group, elsewhere), 404);
        assertThat(history(bob, group).size()).isEqualTo(1);

        UUID bobAndCarol = open(bob, org, carol);
        call(alice, HttpMethod.POST, in(direct, message) + "/forward", targets(bobAndCarol), 404);
        call(carol, HttpMethod.POST, in(direct, message) + "/forward", targets(group), 404);
        call(alice, HttpMethod.POST, in(direct, message) + "/forward", targets(group, group), 400);
    }

    // ------------------------------------------------------------------ voice messages

    @Test
    void aVoiceMessageKeepsItsLengthAndShape() throws Exception {
        String file = upload(alice, direct, Map.of("durationMs", 4200, "waveform", "0159"));
        JsonNode sent = call(alice, HttpMethod.POST, "/conversations/" + direct + "/messages",
                Map.of("clientMessageId", "voice-" + UUID.randomUUID(), "attachmentIds", List.of(file)), 201);
        assertThat(sent.get("attachments").get(0).get("durationMs").asInt()).isEqualTo(4200);
        assertThat(sent.get("attachments").get(0).get("waveform").asString()).isEqualTo("0159");
        JsonNode chat = call(bob, HttpMethod.GET, "/conversations/" + direct, null, 200);
        assertThat(chat.get("lastMessage").get("voice").asBoolean()).isTrue();

        Map<String, Object> notAudio = Map.of("fileName", "a.png", "contentType", "image/png", "size", 20,
                "voice", Map.of("durationMs", 1000, "waveform", "1"));
        call(alice, HttpMethod.POST, "/conversations/" + direct + "/attachments", notAudio, 400);
    }

    // ------------------------------------------------------------------ search

    @Test
    void searchFindsPartsOfWordsOnlyWhereYouTakePart() throws Exception {
        text(alice, direct, "The Invoice for March");
        text(alice, group, "invoices are late, 100% sure");
        text(alice, group, "رسالة سرية");
        String deleted = text(alice, group, "invoice draft");
        call(alice, HttpMethod.DELETE, in(group, deleted), null, 200);

        assertThat(bodies(find(alice, "voice"))).containsExactly("invoices are late, 100% sure", "The Invoice for March");
        assertThat(bodies(find(carol, "INVOICE"))).containsExactly("invoices are late, 100% sure");
        assertThat(bodies(find(carol, "سرية"))).hasSize(1);
        assertThat(bodies(find(alice, "0%"))).hasSize(1);
        assertThat(bodies(find(alice, "_nvoice"))).isEmpty();
        assertThat(bodies(find(alice, "invoice&conversationId=" + direct))).containsExactly("The Invoice for March");
        assertThat(find(alice, "voice").get("conversations").size()).isEqualTo(2);

        String search = "/organizations/" + org + "/messages/search?q=";
        call(alice, HttpMethod.GET, search + "a", null, 400);
        call(outsider, HttpMethod.GET, search + "invoice", null, 404);
        call(carol, HttpMethod.GET, search + "invoice&conversationId=" + direct, null, 404);
    }

    @Test
    void searchFindsFileNamesAndPages() throws Exception {
        for (int i = 1; i <= 3; i++) {
            text(bob, direct, "report " + i);
        }
        String file = upload(alice, direct, null);
        call(alice, HttpMethod.POST, "/conversations/" + direct + "/messages",
                Map.of("clientMessageId", "file-" + UUID.randomUUID(), "attachmentIds", List.of(file)), 201);
        assertThat(find(bob, "meeting-rec").get("messages").size()).isEqualTo(1);

        String url = "/api/v1/organizations/" + org + "/messages/search?q=report&limit=2";
        JsonNode first = body(mvc.perform(get(url).header("Authorization", bob.bearer())).andReturn());
        assertThat(bodies(first.get("data"))).containsExactly("report 3", "report 2");
        JsonNode second = body(mvc.perform(get(url + "&cursor=" + first.get("meta").get("nextCursor").asString())
                .header("Authorization", bob.bearer())).andReturn());
        assertThat(bodies(second.get("data"))).containsExactly("report 1");
    }

    // ------------------------------------------------------------------ helpers

    private JsonNode call(Session who, HttpMethod method, String path, Object payload, int expected) throws Exception {
        var request = request(method, "/api/v1" + path).header("Authorization", who.bearer());
        if (payload != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(toJson(payload));
        }
        JsonNode body = body(mvc.perform(request).andExpect(status().is(expected)).andReturn());
        return body.has("data") ? body.get("data") : body;
    }

    private void join(UUID orgId, Session s) {
        jdbc.update("""
                insert into organization_members (id, organization_id, user_id, role, created_at, updated_at, version)
                values (?, ?, ?, 'AGENT', now(), now(), 0)""", UUID.randomUUID(), orgId, s.userId());
    }

    private UUID open(Session me, UUID orgId, Session other) throws Exception {
        return id(call(me, HttpMethod.POST, "/organizations/" + orgId + "/conversations",
                Map.of("type", "DIRECT", "userIds", List.of(other.userId())), 201));
    }

    private String text(Session me, UUID conversation, String body) throws Exception {
        return call(me, HttpMethod.POST, "/conversations/" + conversation + "/messages",
                Map.of("clientMessageId", "t-" + UUID.randomUUID(), "body", body), 201).get("id").asString();
    }

    private String upload(Session me, UUID conversation, Map<String, Object> voice) throws Exception {
        Map<String, Object> file = new java.util.HashMap<>(Map.of("fileName", "meeting-recording.ogg", "contentType", "audio/ogg",
                "size", OGG.length));
        if (voice != null) {
            file.put("voice", voice);
        }
        JsonNode prepared = call(me, HttpMethod.POST, "/conversations/" + conversation + "/attachments", file, 201);
        mvc.perform(put(prepared.get("upload").get("url").asString()).contentType("audio/ogg").content(OGG))
                .andExpect(status().is2xxSuccessful());
        String id = prepared.get("attachment").get("id").asString();
        call(me, HttpMethod.POST, "/attachments/" + id + "/complete", null, 200);
        return id;
    }

    private JsonNode history(Session me, UUID conversation) throws Exception {
        return call(me, HttpMethod.GET, "/conversations/" + conversation + "/messages", null, 200);
    }

    private JsonNode find(Session me, String query) throws Exception {
        return call(me, HttpMethod.GET, "/organizations/" + org + "/messages/search?q=" + query, null, 200);
    }

    private static Map<String, Object> targets(UUID... conversations) {
        return Map.of("targets", java.util.Arrays.stream(conversations)
                .map(c -> Map.of("conversationId", c, "clientMessageId", "f-" + UUID.randomUUID())).toList());
    }

    private static List<String> bodies(JsonNode found) {
        List<String> out = new ArrayList<>();
        found.get("messages").forEach(m -> out.add(m.get("body").asString()));
        return out;
    }

    private static List<String> emojis(JsonNode message) {
        List<String> out = new ArrayList<>();
        message.get("reactions").forEach(r -> out.add(r.get("emoji").asString()));
        return out;
    }

    private static String in(UUID conversation, String message) {
        return "/conversations/" + conversation + "/messages/" + message;
    }

    private static UUID id(JsonNode data) {
        return UUID.fromString(data.get("id").asString());
    }
}
