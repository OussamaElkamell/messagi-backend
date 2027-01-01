package com.universal.messenger.conversation.internal;

import com.universal.messenger.conversation.internal.Views.GroupCallMemberView;
import com.universal.messenger.conversation.internal.Views.GroupCallSignal;
import com.universal.messenger.conversation.internal.Views.GroupCallView;
import com.universal.messenger.conversation.internal.Views.UserRef;
import com.universal.messenger.realtime.PresenceService;
import com.universal.messenger.realtime.RealtimePublisher;
import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.user.BlockStatus;
import com.universal.messenger.user.UserService;
import com.universal.messenger.user.UserSummary;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Calls in group conversations. Starting one rings everyone in the group; each person joins, declines,
 * joins late or leaves on their own, and the call ends once fewer than two are left and nobody is being
 * rung. Browsers connect directly to each other, so the number of people is limited. Every change is made
 * under the conversation's row lock, which puts joins, departures and the sweep in one order.
 */
@Service
public class GroupCallService {

    private static final Logger log = LoggerFactory.getLogger(GroupCallService.class);
    private static final Set<String> SIGNAL_TYPES = Set.of("offer", "answer", "ice");
    private static final Set<GroupCallState> IN_CALL = Set.of(GroupCallState.JOINED);
    private static final Set<GroupCallState> IN_CALL_OR_RINGING = Set.of(GroupCallState.JOINED, GroupCallState.RINGING);

    private final GroupCallRepository calls;
    private final GroupCallMemberRepository members;
    private final CallRepository directCalls;
    private final ConversationGuard guard;
    private final ConversationLocks locks;
    private final ConversationRepository conversations;
    private final ParticipantRepository participants;
    private final MessageService messages;
    private final UserService users;
    private final RealtimePublisher publisher;
    private final PresenceService presence;
    private final PushNotifier notifier;
    private final CallProperties properties;
    private final TransactionTemplate tx;
    /** People in a call who are offline, and since when (per instance; the sweep is idempotent). */
    private final Map<UUID, Instant> offlineSince = new ConcurrentHashMap<>();

    GroupCallService(GroupCallRepository calls, GroupCallMemberRepository members, CallRepository directCalls,
            ConversationGuard guard, ConversationLocks locks, ConversationRepository conversations,
            ParticipantRepository participants, MessageService messages, UserService users, RealtimePublisher publisher,
            PresenceService presence, PushNotifier notifier, CallProperties properties,
            PlatformTransactionManager transactionManager) {
        this.calls = calls;
        this.members = members;
        this.directCalls = directCalls;
        this.guard = guard;
        this.locks = locks;
        this.conversations = conversations;
        this.participants = participants;
        this.messages = messages;
        this.users = users;
        this.publisher = publisher;
        this.presence = presence;
        this.notifier = notifier;
        this.properties = properties;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** Rings the group. If two people start a call at the same moment, the second one joins the first's. */
    @Transactional
    public GroupCallView start(UUID userId, UUID conversationId, CallKind kind, String device) {
        if (!guard.require(conversationId, userId).conversation().isGroup()) {
            throw ApiException.badRequest("not_a_group", "This is not a group conversation");
        }
        Conversation conversation = locks.lock(conversationId);
        GroupCall live = calls.findByConversationIdAndEndedAtIsNull(conversationId).orElse(null);
        if (live != null) {
            return join(live, userId, device);
        }
        requireFree(userId, null);
        List<UUID> others = participants.findActiveUserIds(conversationId).stream().filter(id -> !id.equals(userId)).toList();
        if (others.isEmpty()) {
            throw ApiException.conflict("nobody_to_call", "There's nobody else in this group to call");
        }
        GroupCall call = calls.saveAndFlush(new GroupCall(conversation, userId, kind));
        Instant now = Instant.now();
        GroupCallMember me = new GroupCallMember(call.getId(), userId, GroupCallState.LEFT);
        me.join(device, now);
        members.save(me);
        Set<UUID> dontRing = busyAmong(others);
        users.blockStatuses(userId, others).forEach((id, status) -> {
            if (status != BlockStatus.NONE && status.any()) {
                dontRing.add(id);
            }
        });
        List<UUID> rung = others.stream().filter(id -> !dontRing.contains(id)).toList();
        others.forEach(id -> members.save(new GroupCallMember(call.getId(), id,
                dontRing.contains(id) ? GroupCallState.MISSED : GroupCallState.RINGING)));
        members.flush();
        if (rung.isEmpty()) {
            throw ApiException.conflict("everyone_busy", "Nobody in this group can take a call right now");
        }
        GroupCallView view = announce(call);
        notifier.ringing(view, rung);
        return view;
    }

    /** Joins from this tab: on the first ring, late, again after leaving, or moving here from another device. */
    @Transactional
    public GroupCallView join(UUID userId, UUID callId, String device) {
        GroupCall call = lock(userId, callId);
        if (!call.isLive()) {
            throw ApiException.conflict("call_ended", "This call has ended");
        }
        return join(call, userId, device);
    }

    private GroupCallView join(GroupCall call, UUID userId, String device) {
        requireFree(userId, call.getId());
        List<GroupCallMember> all = members.findByCallId(call.getId());
        GroupCallMember me = all.stream().filter(m -> m.getUserId().equals(userId)).findFirst()
                .orElseGet(() -> new GroupCallMember(call.getId(), userId, GroupCallState.LEFT)); // joined the group meanwhile
        if (me.holds(device)) {
            return view(call); // a retry
        }
        long others = all.stream().filter(m -> m.is(GroupCallState.JOINED) && !m.getUserId().equals(userId)).count();
        int limit = limit(call);
        if (others >= limit) {
            throw ApiException.conflict("call_full", "This call is full (" + limit + " people)");
        }
        boolean wasRinging = me.is(GroupCallState.RINGING);
        Instant now = Instant.now();
        me.join(device, now);
        members.saveAndFlush(me);
        offlineSince.remove(me.getId());
        if (others > 0) {
            call.answered(now);
        }
        List<UUID> tooLate = others + 1 < limit ? List.of() : stopRinging(all);
        GroupCallView view = announce(call);
        if (wasRinging) {
            notifier.ringingEnded(view, List.of(userId), false);
        }
        notifier.ringingEnded(view, tooLate, true);
        return view;
    }

    /**
     * Leaves, or declines while it rings. Harmless when repeated. {@code device}, when given, must be the
     * one in the call: a closing tab must not cut off the device the call was moved to.
     */
    @Transactional
    public GroupCallView leave(UUID userId, UUID callId, String device) {
        GroupCall call = lock(userId, callId);
        GroupCallMember me = members.findByCallIdAndUserId(callId, userId).orElse(null);
        if (call.isLive() && me != null) {
            if (me.is(GroupCallState.RINGING)) {
                me.become(GroupCallState.DECLINED);
                settle(call, userId, List.of(userId), List.of());
            } else if (me.is(GroupCallState.JOINED) && (device == null || me.holds(device))) {
                me.become(GroupCallState.LEFT);
                settle(call, userId, List.of(), List.of());
            }
        }
        return view(call);
    }

    /** Live calls of the user's groups: shown as ringing, as joined, or as "join the call" in the conversation. */
    @Transactional(readOnly = true)
    public List<GroupCallView> live(UUID userId) {
        List<GroupCall> live = calls.findLiveFor(userId);
        return live.stream().map(this::view).toList();
    }

    /** Forwards an SDP offer/answer or ICE candidate to another person's tab in the same call. */
    @Transactional(readOnly = true)
    public void relay(UUID userId, UUID callId, String fromDevice, UUID toUserId, String link, String type, String sdp,
            String candidate, String sdpMid, Integer sdpMLineIndex) {
        if (!SIGNAL_TYPES.contains(type)) {
            throw ApiException.badRequest("invalid_signal", "Unknown signal type");
        }
        GroupCallMember from = members.findByCallIdAndUserId(callId, userId).filter(m -> m.holds(fromDevice))
                .orElseThrow(() -> ApiException.forbidden("not_in_call", "You are not in this call on this device"));
        GroupCallMember to = members.findByCallIdAndUserId(from.getCallId(), toUserId).filter(m -> m.is(GroupCallState.JOINED))
                .orElseThrow(() -> ApiException.conflict("recipient_left", "This person is not in the call"));
        publisher.toUsers(List.of(toUserId), "group-call.signal",
                new GroupCallSignal(callId, userId, fromDevice, to.getDevice(), link, type, sdp, candidate, sdpMid, sdpMLineIndex));
    }

    /** Stops calls that ring out, and takes out people who lost their connection or were removed from the group. */
    @Scheduled(fixedDelay = 5_000, initialDelay = 5_000)
    void sweep() {
        Set<UUID> watched = new HashSet<>();
        for (UUID callId : calls.findLiveIds()) {
            try {
                tx.executeWithoutResult(status -> watched.addAll(sweep(callId)));
            } catch (RuntimeException e) {
                log.warn("Could not check group call {}: {}", callId, e.getMessage());
            }
        }
        offlineSince.keySet().retainAll(watched);
    }

    private List<UUID> sweep(UUID callId) {
        UUID conversationId = calls.findConversationId(callId).orElse(null);
        if (conversationId == null || !conversations.existsById(conversationId)) {
            return List.of();
        }
        locks.lock(conversationId);
        GroupCall call = calls.findById(callId).filter(GroupCall::isLive).orElse(null);
        if (call == null) {
            return List.of();
        }
        Instant now = Instant.now();
        List<GroupCallMember> all = members.findByCallId(callId);
        Set<UUID> inGroup = new HashSet<>(participants.findActiveUserIds(conversationId));
        Set<UUID> online = presence.onlineAmong(all.stream().filter(m -> m.is(GroupCallState.JOINED)).map(GroupCallMember::getUserId).toList());
        boolean rangOut = call.getCreatedAt().plus(properties.ringTimeout()).isBefore(now);
        List<UUID> missed = new ArrayList<>();
        List<UUID> removed = new ArrayList<>();
        boolean changed = false;
        for (GroupCallMember m : all) {
            boolean out = !inGroup.contains(m.getUserId());
            if (m.is(GroupCallState.RINGING) && (out || rangOut)) {
                m.become(GroupCallState.MISSED);
                (out ? removed : missed).add(m.getUserId());
                changed = true;
            } else if (m.is(GroupCallState.JOINED)) {
                if (!out && online.contains(m.getUserId())) {
                    offlineSince.remove(m.getId());
                } else if (out || offlineSince.computeIfAbsent(m.getId(), id -> now).plus(properties.disconnectGrace()).isBefore(now)) {
                    m.become(GroupCallState.LEFT);
                    changed = true;
                }
            }
        }
        if (changed || all.stream().noneMatch(m -> m.is(GroupCallState.JOINED))) {
            settle(call, null, removed, missed);
        }
        return all.stream().filter(m -> m.is(GroupCallState.JOINED)).map(GroupCallMember::getId).toList();
    }

    /** After someone stopped ringing or left: ends the call when it makes no sense anymore, and tells everyone. */
    private void settle(GroupCall call, UUID by, List<UUID> answeredOrOut, List<UUID> missed) {
        members.flush();
        List<GroupCallMember> all = members.findByCallId(call.getId());
        long in = all.stream().filter(m -> m.is(GroupCallState.JOINED)).count();
        boolean ringing = all.stream().anyMatch(m -> m.is(GroupCallState.RINGING));
        List<UUID> nowMissed = new ArrayList<>(missed);
        // One person waiting for others who are still being rung is fine; one person left over is not.
        boolean over = in == 0 || (in == 1 && !ringing);
        if (over) {
            nowMissed.addAll(stopRinging(all));
            all.stream().filter(m -> m.is(GroupCallState.JOINED)).forEach(m -> m.become(GroupCallState.LEFT));
            members.flush();
            call.end(outcome(call, by, all), Instant.now());
        }
        GroupCallView view = announce(call);
        notifier.ringingEnded(view, answeredOrOut, false);
        notifier.ringingEnded(view, nowMissed, true);
        if (over) {
            record(call, view, all, by);
        }
    }

    private static CallOutcome outcome(GroupCall call, UUID by, List<GroupCallMember> all) {
        if (call.getAnsweredAt() != null) {
            return CallOutcome.COMPLETED;
        }
        if (call.getStarterId().equals(by)) {
            return CallOutcome.CANCELED;
        }
        return all.stream().anyMatch(m -> m.is(GroupCallState.MISSED)) ? CallOutcome.MISSED : CallOutcome.DECLINED;
    }

    /** The call's line in the history. Whoever ended it (or started it) has read it. */
    private void record(GroupCall call, GroupCallView view, List<GroupCallMember> all, UUID by) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("callId", call.getId());
        data.put("group", true);
        data.put("kind", call.getKind());
        data.put("outcome", call.getOutcome());
        data.put("durationSeconds", call.duration().toSeconds());
        data.put("callerId", call.getStarterId());
        data.put("actorName", view.starter().displayName());
        data.put("joinedIds", all.stream().filter(m -> m.getJoinedAt() != null).map(GroupCallMember::getUserId).toList());
        data.put("missedIds", all.stream().filter(m -> m.is(GroupCallState.MISSED)).map(GroupCallMember::getUserId).toList());
        messages.appendSystem(call.getConversationId(), by != null ? by : call.getStarterId(), "call.ended", data);
    }

    private List<UUID> stopRinging(List<GroupCallMember> all) {
        List<GroupCallMember> ringing = all.stream().filter(m -> m.is(GroupCallState.RINGING)).toList();
        ringing.forEach(m -> m.become(GroupCallState.MISSED));
        members.flush();
        return ringing.stream().map(GroupCallMember::getUserId).toList();
    }

    /** Everyone in the group hears about every change, and so does someone just removed from it. */
    private GroupCallView announce(GroupCall call) {
        call.changed();
        calls.saveAndFlush(call);
        GroupCallView view = view(call);
        Set<UUID> audience = new HashSet<>(participants.findActiveUserIds(call.getConversationId()));
        view.members().forEach(m -> audience.add(m.user().id()));
        publisher.toUsers(audience, "group-call.updated", view);
        return view;
    }

    private GroupCall lock(UUID userId, UUID callId) {
        UUID conversationId = calls.findConversationId(callId).orElseThrow(GroupCallService::notFound);
        try {
            guard.require(conversationId, userId);
        } catch (ApiException e) {
            throw notFound();
        }
        locks.lock(conversationId);
        return calls.findById(callId).orElseThrow(GroupCallService::notFound);
    }

    private static ApiException notFound() {
        return ApiException.notFound("call_not_found", "Call not found");
    }

    private void requireFree(UUID userId, UUID exceptCallId) {
        boolean elsewhere = calls.findLiveFor(userId).stream().filter(c -> !c.getId().equals(exceptCallId))
                .anyMatch(c -> members.findByCallIdAndUserId(c.getId(), userId).filter(m -> m.is(GroupCallState.JOINED)).isPresent());
        if (elsewhere || !directCalls.findLiveInvolving(List.of(userId)).isEmpty()) {
            throw ApiException.conflict("already_in_call", "You are already in a call. End it first");
        }
    }

    private Set<UUID> busyAmong(Collection<UUID> userIds) {
        Set<UUID> busy = new HashSet<>(calls.findBusy(userIds, IN_CALL_OR_RINGING));
        directCalls.findLiveInvolving(List.copyOf(userIds)).forEach(c -> {
            busy.add(c.getCallerId());
            busy.add(c.getCalleeId());
        });
        return busy;
    }

    /** For one-to-one calls: whether this person is in a group call. */
    boolean isInCall(UUID userId) {
        return !calls.findBusy(List.of(userId), IN_CALL).isEmpty();
    }

    /** For one-to-one calls: whether this person is in a group call or being rung for one. */
    boolean isBusy(UUID userId) {
        return !calls.findBusy(List.of(userId), IN_CALL_OR_RINGING).isEmpty();
    }

    private int limit(GroupCall call) {
        return call.getKind() == CallKind.VIDEO ? properties.groupVideoLimit() : properties.groupAudioLimit();
    }

    private GroupCallView view(GroupCall call) {
        List<GroupCallMember> all = members.findByCallId(call.getId());
        Set<UUID> ids = new HashSet<>();
        ids.add(call.getStarterId());
        all.forEach(m -> ids.add(m.getUserId()));
        Map<UUID, UserSummary> people = users.getSummaries(List.copyOf(ids));
        String title = conversations.findById(call.getConversationId()).map(Conversation::getTitle).orElse("Group");
        return new GroupCallView(call.getId(), call.getConversationId(), call.getOrganizationId(), title, call.getKind(),
                call.getOutcome(), ref(people, call.getStarterId()),
                all.stream().sorted(Comparator.comparing(GroupCallMember::getJoinedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                                .thenComparing(GroupCallMember::getId))
                        .map(m -> new GroupCallMemberView(ref(people, m.getUserId()), m.getState(), m.getDevice(), m.getJoinedAt()))
                        .toList(),
                limit(call), call.getRevision(), call.getCreatedAt(), call.getAnsweredAt(), call.getEndedAt());
    }

    private static UserRef ref(Map<UUID, UserSummary> people, UUID id) {
        UserSummary s = people.get(id);
        return s == null ? new UserRef(id, "Unknown person", null) : new UserRef(id, s.displayName(), s.avatarUrl());
    }
}
