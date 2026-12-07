package com.universal.messenger.conversation.internal;

import com.universal.messenger.shared.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** A one-to-one call in a direct conversation. State changes are guarded by optimistic locking. */
@Entity
@Table(name = "calls")
public class Call extends BaseEntity {

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Column(name = "conversation_id", nullable = false, updatable = false)
    private UUID conversationId;

    @Column(name = "caller_id", nullable = false, updatable = false)
    private UUID callerId;

    @Column(name = "callee_id", nullable = false, updatable = false)
    private UUID calleeId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private CallKind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private CallStatus status;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private CallOutcome outcome;

    @Column(name = "caller_device", nullable = false, updatable = false, length = 64)
    private String callerDevice;

    @Column(name = "callee_device", length = 64)
    private String calleeDevice;

    @Column(name = "answered_at")
    private Instant answeredAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "ended_by")
    private UUID endedBy;

    protected Call() {
    }

    Call(Conversation conversation, UUID callerId, UUID calleeId, CallKind kind, String callerDevice) {
        this.organizationId = conversation.getOrganizationId();
        this.conversationId = conversation.getId();
        this.callerId = callerId;
        this.calleeId = calleeId;
        this.kind = kind;
        this.status = CallStatus.RINGING;
        this.callerDevice = callerDevice;
    }

    boolean isParty(UUID userId) {
        return callerId.equals(userId) || calleeId.equals(userId);
    }

    boolean isLive() {
        return status != CallStatus.ENDED;
    }

    UUID otherParty(UUID userId) {
        return callerId.equals(userId) ? calleeId : callerId;
    }

    /** The tab of {@code userId} that holds this call, or null while the callee hasn't answered. */
    String deviceOf(UUID userId) {
        return callerId.equals(userId) ? callerDevice : calleeDevice;
    }

    void answer(String device, Instant now) {
        this.status = CallStatus.ACTIVE;
        this.calleeDevice = device;
        this.answeredAt = now;
    }

    void end(CallOutcome outcome, UUID by, Instant now) {
        this.status = CallStatus.ENDED;
        this.outcome = outcome;
        this.endedBy = by;
        this.endedAt = now;
    }

    /** Talk time: from the answer to the end (zero for calls that were never answered). */
    Duration duration() {
        return answeredAt == null || endedAt == null ? Duration.ZERO : Duration.between(answeredAt, endedAt);
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public UUID getCallerId() {
        return callerId;
    }

    public UUID getCalleeId() {
        return calleeId;
    }

    public CallKind getKind() {
        return kind;
    }

    public CallStatus getStatus() {
        return status;
    }

    public CallOutcome getOutcome() {
        return outcome;
    }

    public String getCallerDevice() {
        return callerDevice;
    }

    public String getCalleeDevice() {
        return calleeDevice;
    }

    public Instant getAnsweredAt() {
        return answeredAt;
    }

    public Instant getEndedAt() {
        return endedAt;
    }

    public UUID getEndedBy() {
        return endedBy;
    }
}
