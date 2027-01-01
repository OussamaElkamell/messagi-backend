package com.universal.messenger.conversation.web;

import com.universal.messenger.conversation.internal.CallService;
import com.universal.messenger.conversation.internal.ConversationService;
import com.universal.messenger.conversation.internal.GroupCallService;
import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.shared.ratelimit.RateLimiter;
import java.security.Principal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Controller;

/**
 * Ephemeral client → server signals over STOMP ({@code /app/...}). The user comes from the
 * authenticated STOMP session (never from the payload) and every call goes through the
 * same conversation access checks as the REST API.
 */
@Controller
class ConversationSocketController {

    private static final Logger log = LoggerFactory.getLogger(ConversationSocketController.class);
    private static final int MAX_RECEIPTS = 100;
    private static final int MAX_SDP = 32_000;
    private static final int MAX_CANDIDATE = 1_000;

    private final ConversationService conversations;
    private final CallService calls;
    private final GroupCallService groupCalls;
    private final RateLimiter rateLimiter;

    ConversationSocketController(ConversationService conversations, CallService calls, GroupCallService groupCalls,
            RateLimiter rateLimiter) {
        this.conversations = conversations;
        this.calls = calls;
        this.groupCalls = groupCalls;
        this.rateLimiter = rateLimiter;
    }

    /** "I am (not) typing in this conversation", relayed to the other participants. */
    @MessageMapping("conversations.typing")
    void typing(Principal principal, @Payload TypingFrame frame) {
        if (frame == null || frame.conversationId() == null) {
            return;
        }
        UUID userId = UUID.fromString(principal.getName());
        rateLimiter.check("typing", userId.toString(), 30, Duration.ofSeconds(10));
        conversations.typing(userId, frame.conversationId(), frame.typing());
    }

    /** "These messages reached my device": advances delivery receipts. */
    @MessageMapping("conversations.delivered")
    void delivered(Principal principal, @Payload DeliveredFrame frame) {
        if (frame == null || frame.receipts() == null || frame.receipts().isEmpty()) {
            return;
        }
        Map<UUID, Long> upTo = new LinkedHashMap<>();
        frame.receipts().stream().limit(MAX_RECEIPTS)
                .filter(r -> r.conversationId() != null && r.seq() > 0)
                .forEach(r -> upTo.merge(r.conversationId(), r.seq(), Math::max));
        conversations.markDelivered(UUID.fromString(principal.getName()), upTo);
    }

    /** WebRTC signalling for a call: relayed to the tab of the other party that holds the call. */
    @MessageMapping("calls.signal")
    void callSignal(Principal principal, @Payload SignalFrame frame) {
        if (frame == null || frame.callId() == null || frame.type() == null) {
            return;
        }
        checkSize(frame.sdp(), frame.candidate(), frame.sdpMid());
        UUID userId = UUID.fromString(principal.getName());
        rateLimiter.check("call-signal", userId.toString(), 300, Duration.ofSeconds(10));
        calls.relay(userId, frame.callId(), frame.device(), frame.type(), frame.sdp(), frame.candidate(), frame.sdpMid(),
                frame.sdpMLineIndex());
    }

    /** The same between two people of a group call; {@code toUserId} says which one. */
    @MessageMapping("group-calls.signal")
    void groupCallSignal(Principal principal, @Payload GroupSignalFrame frame) {
        if (frame == null || frame.callId() == null || frame.type() == null || frame.toUserId() == null || frame.device() == null
                || frame.link() == null || frame.link().length() > 64) {
            return;
        }
        checkSize(frame.sdp(), frame.candidate(), frame.sdpMid());
        UUID userId = UUID.fromString(principal.getName());
        // Joining a full call sets up seven connections at once, each with a couple of dozen candidates.
        rateLimiter.check("group-call-signal", userId.toString(), 800, Duration.ofSeconds(10));
        groupCalls.relay(userId, frame.callId(), frame.device(), frame.toUserId(), frame.link(), frame.type(), frame.sdp(),
                frame.candidate(), frame.sdpMid(), frame.sdpMLineIndex());
    }

    private static void checkSize(String sdp, String candidate, String sdpMid) {
        if ((sdp != null && sdp.length() > MAX_SDP) || (candidate != null && candidate.length() > MAX_CANDIDATE)
                || (sdpMid != null && sdpMid.length() > 64)) {
            throw ApiException.badRequest("signal_too_large", "Signal too large");
        }
    }

    @MessageExceptionHandler
    void onError(Exception e) {
        // Fire-and-forget signals: a refused or rate-limited one is simply dropped.
        if (e instanceof ApiException) {
            log.debug("Socket signal refused: {}", e.getMessage());
        } else {
            log.warn("Socket signal failed", e);
        }
    }

    record TypingFrame(UUID conversationId, boolean typing) {
    }

    record SignalFrame(UUID callId, String device, String type, String sdp, String candidate, String sdpMid,
            Integer sdpMLineIndex) {
    }

    record GroupSignalFrame(UUID callId, String device, UUID toUserId, String link, String type, String sdp, String candidate,
            String sdpMid, Integer sdpMLineIndex) {
    }

    record DeliveredFrame(List<Receipt> receipts) {
    }

    record Receipt(UUID conversationId, long seq) {
    }
}
