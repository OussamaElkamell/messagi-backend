package com.universal.messenger.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.universal.messenger.support.RealtimeTest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.messaging.simp.stomp.StompSession;
import tools.jackson.databind.JsonNode;

/** Group calls: ringing, joining, leaving, limits, signalling between each pair, and the history line. */
class GroupCallIntegrationTest extends RealtimeTest {

    private record Group(UUID org, UUID id) {
    }

    private static String tab(Session s) {
        return "tab-" + s.userId().toString().substring(24);
    }

    private Group group(Session admin, Session... others) throws Exception {
        UUID org = id(send(admin, "/api/v1/organizations", Map.of("name", "Calls"), 201));
        for (Session s : others) {
            addMember(org, s);
        }
        return new Group(org, id(send(admin, "/api/v1/organizations/" + org + "/conversations", Map.of("type", "GROUP", "title", "Team",
                "userIds", Arrays.stream(others).map(Session::userId).toList()), 201)));
    }

    private void addMember(UUID org, Session s) {
        jdbc.update("""
                insert into organization_members (id, organization_id, user_id, role, created_at, updated_at, version)
                values (?, ?, ?, 'AGENT', now(), now(), 0)""", UUID.randomUUID(), org, s.userId());
    }

    private JsonNode send(Session s, String path, Object body, int expected) throws Exception {
        return body(mvc.perform(post(path).header("Authorization", s.bearer()).contentType(MediaType.APPLICATION_JSON).content(toJson(body)))
                .andExpect(status().is(expected)).andReturn());
    }

    private static UUID id(JsonNode response) {
        return UUID.fromString(response.get("data").get("id").asString());
    }

    private JsonNode start(Session s, Group g, String kind) throws Exception {
        return send(s, "/api/v1/conversations/" + g.id() + "/group-calls", Map.of("kind", kind, "device", tab(s)), 200).get("data");
    }

    private JsonNode join(Session s, UUID call, int expected) throws Exception {
        JsonNode response = send(s, "/api/v1/group-calls/" + call + "/join", Map.of("device", tab(s)), expected);
        return expected == 200 ? response.get("data") : response;
    }

    private JsonNode leave(Session s, UUID call) throws Exception {
        return send(s, "/api/v1/group-calls/" + call + "/leave", Map.of(), 200).get("data");
    }

    private JsonNode live(Session s) throws Exception {
        return body(mvc.perform(get("/api/v1/group-calls/live").header("Authorization", s.bearer())).andExpect(status().isOk()).andReturn())
                .get("data");
    }

    private JsonNode lastMessage(Session s, Group g) throws Exception {
        JsonNode list = body(mvc.perform(get("/api/v1/conversations/" + g.id() + "/messages?limit=1").header("Authorization", s.bearer()))
                .andExpect(status().isOk()).andReturn()).get("data");
        return list.get(list.size() - 1);
    }

    private static String state(JsonNode call, Session s) {
        return StreamSupport.stream(call.get("members").spliterator(), false)
                .filter(m -> m.get("user").get("id").asString().equals(s.userId().toString()))
                .map(m -> m.get("state").asString()).findFirst().orElse("NONE");
    }

    private static List<String> ids(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).map(JsonNode::asString).toList();
    }

    private void until(Callable<Boolean> condition) throws Exception {
        long deadline = System.currentTimeMillis() + 12_000;
        while (!condition.call()) {
            assertThat(System.currentTimeMillis()).as("still waiting").isLessThan(deadline);
            Thread.sleep(200);
        }
    }

    @Test
    void peopleJoinTalkLeaveAndComeBack() throws Exception {
        Session alice = register("GcAlice");
        Session bob = register("GcBob");
        Session carol = register("GcCarol");
        Group g = group(alice, bob, carol);
        StompSession aliceWs = connect(alice);
        BlockingQueue<JsonNode> aliceEvents = events(aliceWs);
        StompSession bobWs = connect(bob);
        BlockingQueue<JsonNode> bobEvents = events(bobWs);
        StompSession carolWs = connect(carol);
        BlockingQueue<JsonNode> carolEvents = events(carolWs);

        UUID call = UUID.fromString(start(alice, g, "VIDEO").get("id").asString());
        JsonNode ringing = next(bobEvents, "group-call.updated");
        assertThat(ringing.get("title").asString()).isEqualTo("Team");
        assertThat(ringing.get("starter").get("displayName").asString()).isEqualTo("GcAlice");
        assertThat(ringing.get("maxPeople").asInt()).isEqualTo(4);
        assertThat(List.of(state(ringing, alice), state(ringing, bob), state(ringing, carol))).containsExactly("JOINED", "RINGING", "RINGING");

        JsonNode joined = join(bob, call, 200);
        assertThat(joined.get("revision").asLong()).isGreaterThan(ringing.get("revision").asLong());
        assertThat(joined.hasNonNull("answeredAt")).isTrue();
        assertThat(live(carol).get(0).get("id").asString()).isEqualTo(call.toString());
        // Carol declines; the call goes on, and she can still come in later.
        assertThat(state(leave(carol, call), carol)).isEqualTo("DECLINED");
        assertThat(state(join(carol, call, 200), carol)).isEqualTo("JOINED");

        // Signals go to the one person they are for.
        send(carolWs, "/app/group-calls.signal", Map.of("callId", call, "device", tab(carol), "toUserId", bob.userId(), "link", "l1",
                "type", "offer", "sdp", "v=0 offer"));
        JsonNode offer = next(bobEvents, "group-call.signal");
        assertThat(offer.get("sdp").asString()).isEqualTo("v=0 offer");
        assertThat(offer.get("link").asString()).isEqualTo("l1");
        assertThat(offer.get("fromUserId").asString()).isEqualTo(carol.userId().toString());
        assertThat(offer.get("fromDevice").asString()).isEqualTo(tab(carol));
        assertThat(offer.get("toDevice").asString()).isEqualTo(tab(bob));
        assertThat(none(aliceEvents, "group-call.signal", 500)).isTrue();

        // Someone who left can't signal, and nobody can signal to them.
        leave(carol, call);
        send(carolWs, "/app/group-calls.signal", Map.of("callId", call, "device", tab(carol), "toUserId", bob.userId(), "link", "l1", "type", "ice"));
        send(bobWs, "/app/group-calls.signal", Map.of("callId", call, "device", tab(bob), "toUserId", carol.userId(), "link", "l1", "type", "ice"));
        assertThat(none(bobEvents, "group-call.signal", 400) && none(carolEvents, "group-call.signal", 400)).isTrue();

        // Two are left; when one goes, the call is over for the other too.
        JsonNode over = leave(bob, call);
        assertThat(over.get("outcome").asString()).isEqualTo("COMPLETED");
        assertThat(live(alice).size()).isZero();
        JsonNode line = lastMessage(alice, g);
        assertThat(line.get("systemEvent").asString()).isEqualTo("call.ended");
        assertThat(line.get("systemData").get("group").asBoolean()).isTrue();
        assertThat(ids(line.get("systemData").get("joinedIds")))
                .containsExactlyInAnyOrder(alice.userId().toString(), bob.userId().toString(), carol.userId().toString());
        assertThat(ids(line.get("systemData").get("missedIds"))).isEmpty();
        assertThat(join(carol, call, 409).get("code").asString()).isEqualTo("call_ended");
        // Leaving twice is harmless, and adds no second line.
        leave(alice, call);
        assertThat(lastMessage(alice, g).get("id").asString()).isEqualTo(line.get("id").asString());
    }

    @Test
    void unansweredCallsEnd() throws Exception {
        Session alice = register("GmAlice");
        Session bob = register("GmBob");
        Session carol = register("GmCarol");
        Group g = group(alice, bob, carol);

        UUID canceled = UUID.fromString(start(alice, g, "AUDIO").get("id").asString());
        assertThat(leave(alice, canceled).get("outcome").asString()).isEqualTo("CANCELED");

        UUID declined = UUID.fromString(start(alice, g, "AUDIO").get("id").asString());
        assertThat(leave(bob, declined).hasNonNull("endedAt")).isFalse();
        assertThat(leave(carol, declined).get("outcome").asString()).isEqualTo("DECLINED");

        UUID missed = UUID.fromString(start(alice, g, "AUDIO").get("id").asString());
        jdbc.update("update group_calls set created_at = now() - interval '2 minutes' where id = ?", missed);
        until(() -> "MISSED".equals(jdbc.queryForObject("select outcome from group_calls where id = ?", String.class, missed)));
        assertThat(ids(lastMessage(bob, g).get("systemData").get("missedIds")))
                .containsExactlyInAnyOrder(bob.userId().toString(), carol.userId().toString());
    }

    @Test
    void oneCallAtATime() throws Exception {
        Session alice = register("GbAlice");
        Session bob = register("GbBob");
        Session carol = register("GbCarol");
        Session mallory = register("GbMallory");
        Group g = group(alice, bob, carol);
        UUID direct = id(send(alice, "/api/v1/organizations/" + g.org() + "/conversations", Map.of("type", "DIRECT", "userIds", List.of(bob.userId())), 201));
        UUID bobCarol = id(send(bob, "/api/v1/organizations/" + g.org() + "/conversations", Map.of("type", "DIRECT", "userIds", List.of(carol.userId())), 201));

        // Bob talks to Carol: both are busy, so nobody can be rung, and no empty call is left behind.
        UUID talk = id(send(bob, "/api/v1/conversations/" + bobCarol + "/calls", Map.of("kind", "AUDIO", "device", tab(bob)), 201));
        assertThat(send(alice, "/api/v1/conversations/" + g.id() + "/group-calls", Map.of("kind", "AUDIO", "device", tab(alice)), 409)
                .get("code").asString()).isEqualTo("everyone_busy");
        assertThat(live(alice).size()).isZero();
        send(bob, "/api/v1/calls/" + talk + "/end", Map.of(), 200);

        // In a group call, or being rung for one, a person can't be reached directly, and can't start another call.
        UUID call = UUID.fromString(start(alice, g, "AUDIO").get("id").asString());
        assertThat(send(alice, "/api/v1/conversations/" + direct + "/calls", Map.of("kind", "AUDIO", "device", tab(alice)), 409)
                .get("code").asString()).isEqualTo("already_in_call");
        join(carol, call, 200);
        assertThat(send(bob, "/api/v1/conversations/" + bobCarol + "/calls", Map.of("kind", "AUDIO", "device", tab(bob)), 409)
                .get("code").asString()).isEqualTo("callee_busy");
        // Calling the group while a call is on joins it.
        assertThat(start(bob, g, "VIDEO").get("id").asString()).isEqualTo(call.toString());

        // Outsiders learn nothing.
        join(mallory, call, 404);
        send(mallory, "/api/v1/group-calls/" + call + "/leave", Map.of(), 404);
        send(mallory, "/api/v1/conversations/" + g.id() + "/group-calls", Map.of("kind", "AUDIO", "device", tab(mallory)), 404);
        assertThat(live(mallory).size()).isZero();
        send(alice, "/api/v1/conversations/" + direct + "/group-calls", Map.of("kind", "AUDIO", "device", tab(alice)), 400);
    }

    @Test
    void videoCallsTakeFourPeopleEvenWhenAllPressJoinTogether() throws Exception {
        Session alice = register("GfAlice");
        List<Session> others = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            others.add(register("GfPerson" + i));
        }
        Group g = group(alice, others.toArray(Session[]::new));
        UUID call = UUID.fromString(start(alice, g, "VIDEO").get("id").asString());
        ExecutorService pool = Executors.newFixedThreadPool(5);
        List<Future<Integer>> results = new ArrayList<>();
        for (Session s : others) {
            results.add(pool.submit(() -> mvc.perform(post("/api/v1/group-calls/" + call + "/join").header("Authorization", s.bearer())
                    .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("device", tab(s))))).andReturn().getResponse().getStatus()));
        }
        List<Integer> codes = new ArrayList<>();
        for (Future<Integer> r : results) {
            codes.add(r.get());
        }
        pool.shutdown();
        assertThat(codes).containsExactlyInAnyOrder(200, 200, 200, 409, 409);
        JsonNode view = live(alice).get(0);
        assertThat(StreamSupport.stream(view.get("members").spliterator(), false).map(m -> m.get("state").asString()))
                .containsExactlyInAnyOrder("JOINED", "JOINED", "JOINED", "JOINED", "MISSED", "MISSED");
    }

    @Test
    void movingToAnotherDeviceAndLosingPeople() throws Exception {
        Session alice = register("GdAlice");
        Session bob = register("GdBob");
        Session carol = register("GdCarol");
        Session dave = register("GdDave");
        Group g = group(alice, bob, carol, dave);
        connect(alice);
        connect(bob);
        connect(carol);
        UUID call = UUID.fromString(start(alice, g, "AUDIO").get("id").asString());
        join(bob, call, 200);
        join(carol, call, 200);
        join(dave, call, 200); // never connected to the realtime channel: offline

        // Bob moves to his phone; the tab he left closes and must not take the phone out of the call.
        send(bob, "/api/v1/group-calls/" + call + "/join", Map.of("device", "bobs-phone-01"), 200);
        JsonNode after = send(bob, "/api/v1/group-calls/" + call + "/leave", Map.of("device", tab(bob)), 200).get("data");
        assertThat(state(after, bob)).isEqualTo("JOINED");

        // Carol is removed from the group: she's out of the call within seconds.
        mvc.perform(delete("/api/v1/conversations/" + g.id() + "/participants/" + carol.userId()).header("Authorization", alice.bearer()))
                .andExpect(status().is2xxSuccessful());
        until(() -> "LEFT".equals(state(live(alice).get(0), carol)));
        join(carol, call, 404);
        assertThat(state(live(alice).get(0), dave)).isEqualTo("JOINED"); // within the grace period

        // A blocked person isn't rung by the one they are blocked with, but may join.
        leave(bob, call);
        leave(dave, call);
        mvc.perform(put("/api/v1/users/" + alice.userId() + "/block").header("Authorization", bob.bearer())).andExpect(status().is2xxSuccessful());
        JsonNode second = start(alice, g, "AUDIO");
        assertThat(state(second, bob)).isEqualTo("MISSED");
        assertThat(state(second, dave)).isEqualTo("RINGING");
    }
}
