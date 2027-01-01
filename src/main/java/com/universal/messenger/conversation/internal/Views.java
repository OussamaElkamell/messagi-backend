package com.universal.messenger.conversation.internal;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** API representations of conversations and messages (what the web app and widget receive). */
public final class Views {

    private Views() {
    }

    public record UserRef(UUID id, String displayName, String avatarUrl) {
    }

    public record ParticipantView(UUID userId, String displayName, String email, String avatarUrl, ParticipantRole role,
            boolean active, long lastReadSeq, long lastDeliveredSeq) {
    }

    public record AttachmentView(UUID id, AttachmentKind kind, String fileName, String contentType, long size,
            Integer width, Integer height, String url, Integer durationMs, String waveform) {
    }

    public record ReplyPreview(UUID id, long seq, UUID senderId, String senderName, String body, boolean deleted,
            AttachmentKind attachmentKind, boolean voice) {
    }

    /** One emoji on a message, and who chose it. */
    public record ReactionView(String emoji, List<UserRef> users) {
    }

    public record MessageView(UUID id, UUID conversationId, long seq, MessageKind kind, UserRef sender, String body,
            String systemEvent, JsonNode systemData, ReplyPreview replyTo, List<AttachmentView> attachments,
            String clientMessageId, Instant createdAt, Instant editedAt, boolean deleted, boolean forwarded,
            Instant pinnedAt, List<ReactionView> reactions) {
    }

    public record MessagePreview(UUID id, long seq, MessageKind kind, UUID senderId, String senderName, String body,
            String systemEvent, JsonNode systemData, int attachmentCount, AttachmentKind attachmentKind, boolean voice, boolean deleted,
            Instant createdAt) {
    }

    /** Blocking between the viewer and the other person of a direct conversation. */
    public record BlockView(boolean byMe, boolean byThem) {
    }

    /** A conversation as seen by one viewer (unread count, archive and mute are personal). */
    public record ConversationView(UUID id, UUID organizationId, ConversationType type, String title, Instant createdAt,
            Instant lastActivityAt, long lastSeq, long unreadCount, boolean archived, boolean muted, ParticipantRole myRole,
            List<ParticipantView> participants, MessagePreview lastMessage, BlockView blocked) {
    }

    public record Receipt(UUID conversationId, UUID userId, long lastReadSeq, long lastDeliveredSeq) {
    }

    public record Typing(UUID conversationId, UUID userId, boolean typing) {
    }

    /** A call as both parties see it. Devices are opaque per-tab ids chosen by the clients. */
    public record CallView(UUID id, UUID conversationId, UUID organizationId, CallKind kind, CallStatus status,
            CallOutcome outcome, UserRef caller, UserRef callee, String callerDevice, String calleeDevice,
            Instant createdAt, Instant answeredAt, Instant endedAt, UUID endedBy) {
    }

    /**
     * WebRTC signalling relayed from one party to the other's call tab: an SDP offer or answer,
     * or an ICE candidate ({@code candidate} null = end of candidates).
     */
    public record CallSignal(UUID callId, UUID fromUserId, String toDevice, String type, String sdp, String candidate,
            String sdpMid, Integer sdpMLineIndex) {
    }

    /** What a browser passes to {@code new RTCPeerConnection({iceServers})}. */
    public record IceServer(List<String> urls, String username, String credential) {
    }

    public record IceConfig(List<IceServer> iceServers, long ttlSeconds) {
    }
}
