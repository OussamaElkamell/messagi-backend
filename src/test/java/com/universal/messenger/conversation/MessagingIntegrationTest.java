package com.universal.messenger.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.universal.messenger.support.IntegrationTest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

class MessagingIntegrationTest extends IntegrationTest {

    // ------------------------------------------------------------------ helpers

    private UUID createOrg(Session owner, String name) throws Exception {
        MvcResult res = mvc.perform(post("/api/v1/organizations").header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("name", name))))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(body(res).get("data").get("id").asString());
    }

    /** Adds a user to an organization directly (stands in for the invitation flow, tested elsewhere). */
    private void addMember(UUID orgId, Session s) {
        jdbc.update("""
                insert into organization_members (id, organization_id, user_id, role, created_at, updated_at, version)
                values (?, ?, ?, 'AGENT', now(), now(), 0)""", UUID.randomUUID(), orgId, s.userId());
    }

    private JsonNode openDirect(Session me, UUID orgId, Session other, int expectedStatus) throws Exception {
        MvcResult res = mvc.perform(post("/api/v1/organizations/" + orgId + "/conversations").header("Authorization", me.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("type", "DIRECT", "userIds", List.of(other.userId())))))
                .andExpect(status().is(expectedStatus)).andReturn();
        return body(res);
    }

    private UUID createGroup(Session me, UUID orgId, String title, Session... members) throws Exception {
        MvcResult res = mvc.perform(post("/api/v1/organizations/" + orgId + "/conversations").header("Authorization", me.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("type", "GROUP", "title", title,
                                "userIds", java.util.Arrays.stream(members).map(Session::userId).toList()))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.type").value("GROUP"))
                .andExpect(jsonPath("$.data.myRole").value("ADMIN"))
                .andReturn();
        return UUID.fromString(body(res).get("data").get("id").asString());
    }

    private JsonNode send(Session me, UUID conversationId, Map<String, Object> payload, int expectedStatus) throws Exception {
        MvcResult res = mvc.perform(post("/api/v1/conversations/" + conversationId + "/messages").header("Authorization", me.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(payload)))
                .andExpect(status().is(expectedStatus)).andReturn();
        return body(res);
    }

    private JsonNode sendText(Session me, UUID conversationId, String text) throws Exception {
        return send(me, conversationId, Map.of("clientMessageId", "c-" + UUID.randomUUID(), "body", text), 201).get("data");
    }

    private JsonNode list(Session me, UUID orgId, String query) throws Exception {
        return body(mvc.perform(get("/api/v1/organizations/" + orgId + "/conversations" + query).header("Authorization", me.bearer()))
                .andExpect(status().isOk()).andReturn());
    }

    private JsonNode history(Session me, UUID conversationId, String query) throws Exception {
        return body(mvc.perform(get("/api/v1/conversations/" + conversationId + "/messages" + query).header("Authorization", me.bearer()))
                .andExpect(status().isOk()).andReturn());
    }

    // ------------------------------------------------------------------ direct messages

    @Test
    void directConversationRoundTrip() throws Exception {
        Session alice = register("Alice");
        Session bob = register("Bob");
        UUID org = createOrg(alice, "Acme");
        addMember(org, bob);

        // Find-or-create: the second call returns the same conversation with 200.
        UUID dm = UUID.fromString(openDirect(alice, org, bob, 201).get("data").get("id").asString());
        assertThat(openDirect(alice, org, bob, 200).get("data").get("id").asString()).isEqualTo(dm.toString());
        assertThat(openDirect(bob, org, alice, 200).get("data").get("id").asString()).isEqualTo(dm.toString());

        // An empty DM only shows for the person who opened it.
        assertThat(list(bob, org, "").get("data").size()).isZero();
        assertThat(list(alice, org, "").get("data").size()).isEqualTo(1);

        // Sending is idempotent on clientMessageId.
        Map<String, Object> hello = Map.of("clientMessageId", "hello-0001", "body", "  Hello Bob  ");
        JsonNode first = send(alice, dm, hello, 201).get("data");
        JsonNode retry = send(alice, dm, hello, 200).get("data");
        assertThat(retry.get("id").asString()).isEqualTo(first.get("id").asString());
        assertThat(first.get("seq").asLong()).isEqualTo(1);
        assertThat(first.get("body").asString()).isEqualTo("Hello Bob");
        // A repeated client id always returns what was stored first: it never creates or changes a message.
        assertThat(send(alice, dm, Map.of("clientMessageId", "hello-0001", "body", "Something else"), 200)
                .get("data").get("body").asString()).isEqualTo("Hello Bob");

        JsonNode reply = send(bob, dm, Map.of("clientMessageId", "reply-0001", "body", "Hi!",
                "replyToId", first.get("id").asString()), 201).get("data");
        assertThat(reply.get("replyTo").get("body").asString()).isEqualTo("Hello Bob");
        assertThat(reply.get("seq").asLong()).isEqualTo(2);

        // Bob now sees the conversation with one unread message (his own reply doesn't count).
        JsonNode bobsView = list(bob, org, "").get("data").get(0);
        assertThat(bobsView.get("unreadCount").asLong()).isZero(); // replying implies he read up to it
        JsonNode alicesView = list(alice, org, "").get("data").get(0);
        assertThat(alicesView.get("unreadCount").asLong()).isEqualTo(1);
        assertThat(alicesView.get("lastMessage").get("body").asString()).isEqualTo("Hi!");
        mvc.perform(get("/api/v1/organizations/" + org + "/conversations/unread-count").header("Authorization", alice.bearer()))
                .andExpect(jsonPath("$.data.count").value(1));

        // Read receipt.
        mvc.perform(post("/api/v1/conversations/" + dm + "/read").header("Authorization", alice.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("seq", 2))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.lastReadSeq").value(2))
                .andExpect(jsonPath("$.data.lastDeliveredSeq").value(2));
        assertThat(list(alice, org, "?filter=UNREAD").get("data").size()).isZero();
        // Reading never goes backwards.
        mvc.perform(post("/api/v1/conversations/" + dm + "/read").header("Authorization", alice.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("seq", 1))))
                .andExpect(jsonPath("$.data.lastReadSeq").value(2));

        // Edit and delete: only by the author; deletion leaves a tombstone without content.
        String firstId = first.get("id").asString();
        mvc.perform(patch("/api/v1/conversations/" + dm + "/messages/" + firstId).header("Authorization", bob.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("body", "hijack"))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("not_your_message"));
        mvc.perform(patch("/api/v1/conversations/" + dm + "/messages/" + firstId).header("Authorization", alice.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("body", "Hello, Bob"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.body").value("Hello, Bob"))
                .andExpect(jsonPath("$.data.editedAt").exists());
        mvc.perform(delete("/api/v1/conversations/" + dm + "/messages/" + firstId).header("Authorization", alice.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(true))
                .andExpect(jsonPath("$.data.body").doesNotExist());
        JsonNode msgs = history(bob, dm, "").get("data");
        assertThat(msgs.size()).isEqualTo(2);
        assertThat(msgs.get(0).get("deleted").asBoolean()).isTrue();
        assertThat(msgs.get(1).get("replyTo").get("deleted").asBoolean()).isTrue();
        assertThat(msgs.get(1).get("replyTo").has("body")).isFalse();

        // Empty and oversized messages are refused.
        send(alice, dm, Map.of("clientMessageId", "empty-0001", "body", "   "), 400);
        send(alice, dm, Map.of("clientMessageId", "long-00001", "body", "x".repeat(4001)), 400);
    }

    @Test
    void historyPagesBackwardsAndCatchesUpForwards() throws Exception {
        Session alice = register("Pager");
        Session bob = register("Paged");
        UUID org = createOrg(alice, "Pages");
        addMember(org, bob);
        UUID dm = UUID.fromString(openDirect(alice, org, bob, 201).get("data").get("id").asString());
        for (int i = 1; i <= 7; i++) {
            sendText(alice, dm, "m" + i);
        }
        JsonNode latest = history(bob, dm, "?limit=3");
        assertThat(latest.get("meta").get("hasMore").asBoolean()).isTrue();
        assertThat(latest.get("data").get(0).get("body").asString()).isEqualTo("m5");
        assertThat(latest.get("data").get(2).get("body").asString()).isEqualTo("m7");

        JsonNode older = history(bob, dm, "?limit=3&before=5");
        assertThat(older.get("data").get(0).get("body").asString()).isEqualTo("m2");
        JsonNode oldest = history(bob, dm, "?limit=3&before=2");
        assertThat(oldest.get("data").size()).isEqualTo(1);
        assertThat(oldest.get("meta").get("hasMore").asBoolean()).isFalse();

        JsonNode newer = history(bob, dm, "?after=5");
        assertThat(newer.get("data").size()).isEqualTo(2);
        assertThat(newer.get("data").get(0).get("seq").asLong()).isEqualTo(6);
    }

    // ------------------------------------------------------------------ isolation

    @Test
    void conversationsAreInvisibleOutsideTheirParticipantsAndTenant() throws Exception {
        Session alice = register("IsoAlice");
        Session bob = register("IsoBob");
        Session carol = register("IsoCarol"); // same org, not in the DM
        Session mallory = register("Mallory"); // other tenant
        UUID org = createOrg(alice, "Iso");
        addMember(org, bob);
        addMember(org, carol);
        UUID other = createOrg(mallory, "Evil");

        UUID dm = UUID.fromString(openDirect(alice, org, bob, 201).get("data").get("id").asString());
        JsonNode msg = sendText(alice, dm, "private");

        for (Session outsider : List.of(carol, mallory)) {
            mvc.perform(get("/api/v1/conversations/" + dm).header("Authorization", outsider.bearer()))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("conversation_not_found"));
            mvc.perform(get("/api/v1/conversations/" + dm + "/messages").header("Authorization", outsider.bearer()))
                    .andExpect(status().isNotFound());
            send(outsider, dm, Map.of("clientMessageId", "intrude-01", "body", "hi"), 404);
            mvc.perform(delete("/api/v1/conversations/" + dm + "/messages/" + msg.get("id").asString())
                    .header("Authorization", outsider.bearer())).andExpect(status().isNotFound());
            mvc.perform(post("/api/v1/conversations/" + dm + "/attachments").header("Authorization", outsider.bearer())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(toJson(Map.of("fileName", "a.png", "contentType", "image/png", "size", 10))))
                    .andExpect(status().isNotFound());
        }
        // Another tenant can't list this org's conversations, nor open a DM with its members.
        mvc.perform(get("/api/v1/organizations/" + org + "/conversations").header("Authorization", mallory.bearer()))
                .andExpect(status().isNotFound());
        openDirect(mallory, other, alice, 400);
        assertThat(openDirect(mallory, other, alice, 400).get("code").asString()).isEqualTo("not_organization_member");
    }

    // ------------------------------------------------------------------ groups

    @Test
    void groupMembershipRulesAndSystemMessages() throws Exception {
        Session alice = register("GAlice");
        Session bob = register("GBob");
        Session carol = register("GCarol");
        Session dave = register("GDave");
        UUID org = createOrg(alice, "Groups");
        addMember(org, bob);
        addMember(org, carol);
        addMember(org, dave);

        UUID group = createGroup(alice, org, "Launch team", bob, carol);
        // Groups appear for every member immediately, with a "created" system message.
        JsonNode bobsList = list(bob, org, "?filter=GROUPS").get("data");
        assertThat(bobsList.size()).isEqualTo(1);
        assertThat(bobsList.get(0).get("lastMessage").get("kind").asString()).isEqualTo("SYSTEM");
        assertThat(list(dave, org, "").get("data").size()).isZero();

        sendText(bob, group, "Hi team");

        // Any member can add people. Newcomers get the group's history for context; only the
        // "you were added" notice counts as unread for them.
        mvc.perform(post("/api/v1/conversations/" + group + "/participants").header("Authorization", bob.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("userIds", List.of(dave.userId())))))
                .andExpect(status().isOk());
        JsonNode davesHistory = history(dave, group, "").get("data");
        assertThat(davesHistory.findValuesAsString("body")).contains("Hi team");
        assertThat(list(dave, org, "").get("data").get(0).get("unreadCount").asLong()).isEqualTo(1);

        // Only admins remove others; members can leave.
        mvc.perform(delete("/api/v1/conversations/" + group + "/participants/" + carol.userId()).header("Authorization", bob.bearer()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("not_group_admin"));
        mvc.perform(delete("/api/v1/conversations/" + group + "/participants/" + carol.userId()).header("Authorization", alice.bearer()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/conversations/" + group + "/messages").header("Authorization", carol.bearer()))
                .andExpect(status().isNotFound());

        // When the only admin leaves, the longest-standing member becomes admin.
        mvc.perform(delete("/api/v1/conversations/" + group + "/participants/" + alice.userId()).header("Authorization", alice.bearer()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/conversations/" + group).header("Authorization", bob.bearer()))
                .andExpect(jsonPath("$.data.myRole").value("ADMIN"));

        // Renaming is recorded for everyone.
        mvc.perform(patch("/api/v1/conversations/" + group).header("Authorization", dave.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("title", "Launch crew"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.title").value("Launch crew"));
        JsonNode events = history(bob, group, "").get("data");
        assertThat(events.findValuesAsString("systemEvent"))
                .contains("group.created", "group.members_added", "group.member_removed", "group.member_left", "group.renamed");

        // Search by title.
        assertThat(list(bob, org, "?q=crew").get("data").size()).isEqualTo(1);
        assertThat(list(bob, org, "?q=nothing-like-this").get("data").size()).isZero();

        // A group must have a title, and only org members can be added.
        Session stranger = register("Stranger");
        mvc.perform(post("/api/v1/conversations/" + group + "/participants").header("Authorization", bob.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("userIds", List.of(stranger.userId())))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("not_organization_member"));
    }

    @Test
    void leavingTheOrganizationRemovesYouFromItsConversations() throws Exception {
        Session alice = register("OrgAlice");
        Session bob = register("OrgBob");
        UUID org = createOrg(alice, "Leavers");
        addMember(org, bob);
        UUID dm = UUID.fromString(openDirect(alice, org, bob, 201).get("data").get("id").asString());
        sendText(alice, dm, "before");

        UUID memberId = jdbc.queryForObject("select id from organization_members where organization_id = ? and user_id = ?",
                UUID.class, org, bob.userId());
        mvc.perform(delete("/api/v1/organizations/" + org + "/members/" + memberId).header("Authorization", alice.bearer()))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/conversations/" + dm).header("Authorization", bob.bearer())).andExpect(status().isNotFound());
        JsonNode res = send(alice, dm, Map.of("clientMessageId", "after-0001", "body", "still there?"), 409);
        assertThat(res.get("code").asString()).isEqualTo("recipient_unavailable");
    }

    // ------------------------------------------------------------------ settings and blocks

    @Test
    void archiveMuteAndBlock() throws Exception {
        Session alice = register("BAlice");
        Session bob = register("BBob");
        UUID org = createOrg(alice, "Blocks");
        addMember(org, bob);
        UUID dm = UUID.fromString(openDirect(alice, org, bob, 201).get("data").get("id").asString());
        sendText(bob, dm, "ping");

        mvc.perform(patch("/api/v1/conversations/" + dm + "/settings").header("Authorization", alice.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("archived", true, "muted", true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.archived").value(true))
                .andExpect(jsonPath("$.data.muted").value(true));
        assertThat(list(alice, org, "").get("data").size()).isZero();
        assertThat(list(alice, org, "?filter=ARCHIVED").get("data").size()).isEqualTo(1);
        mvc.perform(get("/api/v1/organizations/" + org + "/conversations/unread-count").header("Authorization", alice.bearer()))
                .andExpect(jsonPath("$.data.count").value(0));
        // A new message brings an archived conversation back.
        sendText(bob, dm, "pong");
        assertThat(list(alice, org, "").get("data").size()).isEqualTo(1);

        // Blocking stops messages both ways and is visible to both sides.
        mvc.perform(put("/api/v1/users/" + bob.userId() + "/block").header("Authorization", alice.bearer()))
                .andExpect(status().isNoContent());
        send(bob, dm, Map.of("clientMessageId", "blocked-01", "body", "hello?"), 403);
        send(alice, dm, Map.of("clientMessageId", "blocked-02", "body", "hello?"), 403);
        mvc.perform(get("/api/v1/conversations/" + dm).header("Authorization", bob.bearer()))
                .andExpect(jsonPath("$.data.blocked.byThem").value(true))
                .andExpect(jsonPath("$.data.blocked.byMe").value(false));
        mvc.perform(get("/api/v1/users/me/blocks").header("Authorization", alice.bearer()))
                .andExpect(jsonPath("$.data.length()").value(1));
        mvc.perform(put("/api/v1/users/" + alice.userId() + "/block").header("Authorization", alice.bearer()))
                .andExpect(status().isBadRequest());

        mvc.perform(delete("/api/v1/users/" + bob.userId() + "/block").header("Authorization", alice.bearer()))
                .andExpect(status().isNoContent());
        sendText(bob, dm, "back");
    }

    // ------------------------------------------------------------------ attachments

    private static final byte[] PNG = new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n',
            0, 0, 0, 13, 'I', 'H', 'D', 'R', 0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0};

    private JsonNode prepare(Session me, UUID conversationId, String fileName, String type, long size) throws Exception {
        Map<String, Object> req = new HashMap<>(Map.of("fileName", fileName, "contentType", type, "size", size));
        return body(mvc.perform(post("/api/v1/conversations/" + conversationId + "/attachments").header("Authorization", me.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(req)))
                .andReturn());
    }

    @Test
    void attachmentsUploadVerifySendAndDownload() throws Exception {
        Session alice = register("FAlice");
        Session bob = register("FBob");
        UUID org = createOrg(alice, "Files");
        addMember(org, bob);
        UUID dm = UUID.fromString(openDirect(alice, org, bob, 201).get("data").get("id").asString());

        JsonNode prepared = prepare(alice, dm, "pixel.png", "image/png", PNG.length).get("data");
        String attachmentId = prepared.get("attachment").get("id").asString();
        String uploadUrl = prepared.get("upload").get("url").asString();
        assertThat(prepared.get("upload").get("method").asString()).isEqualTo("PUT");

        // Can't send before the bytes are uploaded and verified.
        JsonNode early = send(alice, dm, Map.of("clientMessageId", "early-0001", "attachmentIds", List.of(attachmentId)), 400);
        assertThat(early.get("code").asString()).isEqualTo("invalid_attachment");

        // The signed URL only accepts the declared type and size.
        mvc.perform(put(uploadUrl).contentType("text/html").content(PNG)).andExpect(status().is4xxClientError());
        mvc.perform(put(uploadUrl).contentType("image/png").content(new byte[] {1, 2})).andExpect(status().is4xxClientError());
        mvc.perform(put(uploadUrl).contentType("image/png").content(PNG)).andExpect(status().is2xxSuccessful());

        // Only the uploader completes it.
        mvc.perform(post("/api/v1/attachments/" + attachmentId + "/complete").header("Authorization", bob.bearer()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/attachments/" + attachmentId + "/complete").header("Authorization", alice.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.kind").value("IMAGE"));

        JsonNode msg = send(alice, dm, Map.of("clientMessageId", "photo-0001", "attachmentIds", List.of(attachmentId)), 201).get("data");
        assertThat(msg.get("attachments").size()).isEqualTo(1);
        // An attachment belongs to one message only.
        send(alice, dm, Map.of("clientMessageId", "photo-0002", "attachmentIds", List.of(attachmentId)), 400);

        // Bob downloads it through the signed URL.
        String url = history(bob, dm, "").get("data").get(0).get("attachments").get(0).get("url").asString();
        mvc.perform(get(url))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().bytes(PNG));
        // A tampered grant is refused.
        mvc.perform(get(url.substring(0, url.length() - 2) + "xx")).andExpect(status().is4xxClientError());

        JsonNode shared = body(mvc.perform(get("/api/v1/conversations/" + dm + "/attachments?kinds=IMAGE,VIDEO")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()).andReturn());
        assertThat(shared.get("data").size()).isEqualTo(1);
        JsonNode docs = body(mvc.perform(get("/api/v1/conversations/" + dm + "/attachments?kinds=DOCUMENT")
                .header("Authorization", bob.bearer())).andReturn());
        assertThat(docs.get("data").size()).isZero();
    }

    @Test
    void attachmentsWhoseContentDoesNotMatchTheirTypeAreRejected() throws Exception {
        Session alice = register("XAlice");
        Session bob = register("XBob");
        UUID org = createOrg(alice, "Fakes");
        addMember(org, bob);
        UUID dm = UUID.fromString(openDirect(alice, org, bob, 201).get("data").get("id").asString());

        // Executables and unknown types are refused up front.
        assertThat(prepare(alice, dm, "setup.exe", "application/x-msdownload", 100).get("code").asString())
                .isEqualTo("unsupported_file_type");
        assertThat(prepare(alice, dm, "huge.png", "image/png", 100L * 1024 * 1024).get("code").asString())
                .isEqualTo("file_too_large");

        // HTML disguised as a PNG: the upload succeeds, verification does not.
        byte[] html = "<html><script>alert(1)</script></html>".getBytes();
        JsonNode prepared = prepare(alice, dm, "cat.png", "image/png", html.length).get("data");
        mvc.perform(put(prepared.get("upload").get("url").asString()).contentType("image/png").content(html))
                .andExpect(status().is2xxSuccessful());
        mvc.perform(post("/api/v1/attachments/" + prepared.get("attachment").get("id").asString() + "/complete")
                        .header("Authorization", alice.bearer()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_file"));
    }
}
