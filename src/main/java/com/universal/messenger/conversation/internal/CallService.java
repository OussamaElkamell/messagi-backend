package com.universal.messenger.conversation.internal;

import com.universal.messenger.conversation.internal.ConversationGuard.Access;
import com.universal.messenger.conversation.internal.Views.CallSignal;
import com.universal.messenger.conversation.internal.Views.CallView;
import com.universal.messenger.conversation.internal.Views.IceConfig;
import com.universal.messenger.conversation.internal.Views.IceServer;
import com.universal.messenger.conversation.internal.Views.UserRef;
import com.universal.messenger.realtime.PresenceService;
import com.universal.messenger.realtime.RealtimePublisher;
import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.user.BlockStatus;
import com.universal.messenger.user.UserService;
import com.universal.messenger.user.UserSummary;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * One-to-one calls. The server is the referee, not the media path: it decides who may call whom,
 * keeps each call's state (ringing → active → ended), relays WebRTC signalling between the two
 * browser tabs that own the call, hands out ICE (STUN/TURN) settings, and records the outcome in
 * the conversation. Calls that ring out or lose a party are ended by a sweeper.
 */
@Service
public class CallService {

    private static final Logger log = LoggerFactory.getLogger(CallService.class);
    private static final Set<String> SIGNAL_TYPES = Set.of("offer", "answer", "ice");

    private final CallRepository calls;
    private final ConversationGuard guard;
    private final ConversationLocks locks;
    private final ParticipantRepository participants;
    private final MessageService messages;
    private final UserService users;
    private final RealtimePublisher publisher;
    private final PresenceService presence;
    private final PushNotifier notifier;
    private final GroupCallService groupCalls;
    private final CallProperties properties;
    private final TransactionTemplate tx;
    /** Active calls with a party offline, and since when (per instance; the sweep is idempotent). */
    private final Map<UUID, Instant> offlineSince = new ConcurrentHashMap<>();

    CallService(CallRepository calls, ConversationGuard guard, ConversationLocks locks, ParticipantRepository participants,
            MessageService messages, UserService users, RealtimePublisher publisher, PresenceService presence,
            PushNotifier notifier, GroupCallService groupCalls, CallProperties properties, PlatformTransactionManager transactionManager) {
        this.calls = calls;
        this.guard = guard;
        this.locks = locks;
        this.participants = participants;
        this.messages = messages;
        this.users = users;
        this.publisher = publisher;
        this.presence = presence;
        this.notifier = notifier;
        this.groupCalls = groupCalls;
        this.properties = properties;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** Rings the other person of a direct conversation. */
    @Transactional
    public CallView start(UUID userId, UUID conversationId, CallKind kind, String device) {
        Access access = guard.require(conversationId, userId);
        if (access.conversation().isGroup()) {
            throw ApiException.badRequest("group_calls_unsupported", "Update Messagi to call a group: reload the page");
        }
        UUID calleeId = participants.findActiveUserIds(conversationId).stream()
                .filter(id -> !id.equals(userId)).findFirst()
                .orElseThrow(() -> ApiException.conflict("recipient_unavailable", "This person is no longer in the organization"));
        try {
            guard.require(conversationId, calleeId);
        } catch (ApiException e) {
            throw ApiException.conflict("recipient_unavailable", "This person is no longer in the organization");
        }
        if (users.blockStatuses(userId, List.of(calleeId)).getOrDefault(calleeId, BlockStatus.NONE).any()) {
            throw ApiException.forbidden("blocked", "You can't call this person");
        }
        Conversation conversation = locks.lock(conversationId); // one call set-up at a time per conversation
        for (Call live : calls.findLiveInvolving(List.of(userId, calleeId))) {
            if (live.isParty(userId)) {
                throw ApiException.conflict("already_in_call", "You are already in a call. End it before starting another");
            }
            throw ApiException.conflict("callee_busy", "This person is on another call");
        }
        if (groupCalls.isInCall(userId)) {
            throw ApiException.conflict("already_in_call", "You are already in a call. End it before starting another");
        }
        if (groupCalls.isBusy(calleeId)) {
            throw ApiException.conflict("callee_busy", "This person is on another call");
        }
        Call call = calls.saveAndFlush(new Call(conversation, userId, calleeId, kind, device));
        CallView view = view(call);
        announce(call, view);
        notifier.ringing(view);
        return view;
    }

    /** The callee picks up on one of their devices; their other devices stop ringing. */
    @Transactional
    public CallView accept(UUID userId, UUID callId, String device) {
        Call call = requireParty(callId, userId);
        if (!call.getCalleeId().equals(userId)) {
            throw ApiException.forbidden("not_callee", "Only the person being called can answer");
        }
        requireStatus(call, CallStatus.RINGING);
        call.answer(device, Instant.now());
        calls.saveAndFlush(call);
        CallView view = view(call);
        announce(call, view);
        notifier.ringingEnded(view);
        return view;
    }

    /**
     * Hangs up, cancels or declines, depending on the call's state and who asks. Ending an
     * ended call returns it unchanged, so retries and races between the two sides are harmless.
     */
    @Transactional
    public CallView end(UUID userId, UUID callId, boolean failed) {
        Call call = requireParty(callId, userId);
        if (!call.isLive()) {
            return view(call);
        }
        CallOutcome outcome;
        if (call.getStatus() == CallStatus.RINGING) {
            outcome = call.getCallerId().equals(userId) ? CallOutcome.CANCELED : CallOutcome.DECLINED;
        } else {
            outcome = failed ? CallOutcome.FAILED : CallOutcome.COMPLETED;
        }
        return finish(call, outcome, userId);
    }

    /** Live calls of the user (ringing or active): lets a freshly opened tab show an incoming call. */
    @Transactional(readOnly = true)
    public List<CallView> live(UUID userId) {
        return calls.findLiveInvolving(List.of(userId)).stream().map(this::view).toList();
    }

    @Transactional(readOnly = true)
    public CallView get(UUID userId, UUID callId) {
        return view(requireParty(callId, userId));
    }

    /** Forwards an SDP offer/answer or ICE candidate to the other party's call tab. */
    @Transactional(readOnly = true)
    public void relay(UUID userId, UUID callId, String fromDevice, String type, String sdp, String candidate,
            String sdpMid, Integer sdpMLineIndex) {
        if (!SIGNAL_TYPES.contains(type)) {
            throw ApiException.badRequest("invalid_signal", "Unknown signal type");
        }
        Call call = requireParty(callId, userId);
        if (call.getStatus() != CallStatus.ACTIVE) {
            throw ApiException.conflict("call_not_active", "The call is not connected");
        }
        if (fromDevice == null || !fromDevice.equals(call.deviceOf(userId))) {
            throw ApiException.forbidden("wrong_device", "This call is held by another tab");
        }
        UUID other = call.otherParty(userId);
        publisher.toUsers(List.of(other), "call.signal",
                new CallSignal(callId, userId, call.deviceOf(other), type, sdp, candidate, sdpMid, sdpMLineIndex));
    }

    /** STUN and (when configured) TURN servers, with TURN credentials minted for this user. */
    public IceConfig iceServers(UUID userId) {
        List<IceServer> servers = new ArrayList<>();
        if (!properties.stunUrls().isEmpty()) {
            servers.add(new IceServer(properties.stunUrls(), null, null));
        }
        long ttl = properties.turnCredentialTtl().toSeconds();
        if (properties.turnEnabled()) {
            // coturn "use-auth-secret": username = expiry:user, password = base64(HMAC-SHA1(secret, username)).
            String username = (Instant.now().getEpochSecond() + ttl) + ":" + userId;
            servers.add(new IceServer(properties.turnUrls(), username, hmacSha1(properties.turnSecret(), username)));
        }
        return new IceConfig(servers, ttl);
    }

    /**
     * Ends calls that rang out, and active calls whose party has been offline (no WebSocket
     * session) for longer than the grace period: a closed laptop shouldn't leave a call open.
     */
    @Scheduled(fixedDelay = 5_000, initialDelay = 5_000)
    void sweep() {
        Instant now = Instant.now();
        for (Call ringing : calls.findRingingSince(now.minus(properties.ringTimeout()))) {
            finishQuietly(ringing.getId(), CallOutcome.MISSED);
        }
        Set<UUID> stillActive = ConcurrentHashMap.newKeySet();
        for (Call active : calls.findActive()) {
            stillActive.add(active.getId());
            boolean bothOnline = presence.onlineAmong(List.of(active.getCallerId(), active.getCalleeId())).size() == 2;
            if (bothOnline) {
                offlineSince.remove(active.getId());
            } else if (offlineSince.putIfAbsent(active.getId(), now) != null
                    && offlineSince.get(active.getId()).plus(properties.disconnectGrace()).isBefore(now)) {
                finishQuietly(active.getId(), CallOutcome.FAILED);
            }
        }
        offlineSince.keySet().retainAll(stillActive);
    }

    private void finishQuietly(UUID callId, CallOutcome outcome) {
        try {
            tx.executeWithoutResult(status -> calls.findById(callId)
                    .filter(Call::isLive)
                    .ifPresent(call -> finish(call, outcome, null)));
        } catch (OptimisticLockingFailureException e) {
            // Ended concurrently by a party or another instance: nothing to do.
        } catch (RuntimeException e) {
            log.warn("Could not end call {}: {}", callId, e.getMessage());
        }
    }

    private CallView finish(Call call, CallOutcome outcome, UUID by) {
        boolean wasRinging = call.getStatus() == CallStatus.RINGING;
        call.end(outcome, by, Instant.now());
        calls.saveAndFlush(call);
        offlineSince.remove(call.getId());
        CallView view = view(call);
        announce(call, view);
        if (wasRinging) {
            notifier.ringingEnded(view);
        }
        record(call, view);
        return view;
    }

    /** The call's line in the conversation history. Whoever ended it (or the caller) has read it. */
    private void record(Call call, CallView view) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("callId", call.getId());
        data.put("kind", call.getKind());
        data.put("outcome", call.getOutcome());
        data.put("durationSeconds", call.duration().toSeconds());
        data.put("callerId", call.getCallerId());
        data.put("actorName", view.caller().displayName());
        messages.appendSystem(call.getConversationId(), call.getEndedBy() != null ? call.getEndedBy() : call.getCallerId(),
                "call.ended", data);
    }

    private void announce(Call call, CallView view) {
        publisher.toUsers(List.of(call.getCallerId(), call.getCalleeId()), "call.updated", view);
    }

    private Call requireParty(UUID callId, UUID userId) {
        Call call = calls.findById(callId).filter(c -> c.isParty(userId))
                .orElseThrow(() -> ApiException.notFound("call_not_found", "Call not found"));
        guard.require(call.getConversationId(), userId);
        return call;
    }

    private static void requireStatus(Call call, CallStatus expected) {
        if (call.getStatus() == expected) {
            return;
        }
        if (call.getStatus() == CallStatus.ENDED) {
            throw ApiException.conflict("call_ended", "This call has ended");
        }
        throw ApiException.conflict("call_already_answered", "This call was already answered");
    }

    private CallView view(Call call) {
        Map<UUID, UserSummary> people = users.getSummaries(List.of(call.getCallerId(), call.getCalleeId()));
        return new CallView(call.getId(), call.getConversationId(), call.getOrganizationId(), call.getKind(),
                call.getStatus(), call.getOutcome(), ref(people, call.getCallerId()), ref(people, call.getCalleeId()),
                call.getCallerDevice(), call.getCalleeDevice(), call.getCreatedAt(), call.getAnsweredAt(),
                call.getEndedAt(), call.getEndedBy());
    }

    private static UserRef ref(Map<UUID, UserSummary> people, UUID id) {
        UserSummary s = people.get(id);
        return s == null ? new UserRef(id, "Unknown person", null) : new UserRef(id, s.displayName(), s.avatarUrl());
    }

    private static String hmacSha1(String secret, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return Base64.getEncoder().encodeToString(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA1 unavailable", e);
        }
    }
}
