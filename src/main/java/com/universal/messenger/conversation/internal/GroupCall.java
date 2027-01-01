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

/** A call in a group conversation. Changed only while holding the conversation's row lock. */
@Entity
@Table(name = "group_calls")
public class GroupCall extends BaseEntity {

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Column(name = "conversation_id", nullable = false, updatable = false)
    private UUID conversationId;

    @Column(name = "starter_id", nullable = false, updatable = false)
    private UUID starterId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private CallKind kind;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private CallOutcome outcome;

    @Column(name = "answered_at")
    private Instant answeredAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(nullable = false)
    private long revision;

    protected GroupCall() {
    }

    GroupCall(Conversation conversation, UUID starterId, CallKind kind) {
        this.organizationId = conversation.getOrganizationId();
        this.conversationId = conversation.getId();
        this.starterId = starterId;
        this.kind = kind;
    }

    void changed() {
        revision++;
    }

    void answered(Instant now) {
        if (answeredAt == null) {
            answeredAt = now;
        }
    }

    void end(CallOutcome outcome, Instant now) {
        this.outcome = outcome;
        this.endedAt = now;
    }

    boolean isLive() {
        return endedAt == null;
    }

    Duration duration() {
        return answeredAt == null || endedAt == null ? Duration.ZERO : Duration.between(answeredAt, endedAt);
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public UUID getStarterId() {
        return starterId;
    }

    public CallKind getKind() {
        return kind;
    }

    public CallOutcome getOutcome() {
        return outcome;
    }

    public Instant getAnsweredAt() {
        return answeredAt;
    }

    public Instant getEndedAt() {
        return endedAt;
    }

    public long getRevision() {
        return revision;
    }
}
