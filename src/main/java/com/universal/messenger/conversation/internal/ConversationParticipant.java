package com.universal.messenger.conversation.internal;

import com.universal.messenger.shared.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * A user's membership in a conversation and their personal state in it: receipts (as message
 * sequence numbers), archive and mute. Leaving keeps the row (history, rejoining).
 */
@Entity
@Table(name = "conversation_participants")
public class ConversationParticipant extends BaseEntity {

    @Column(name = "conversation_id", nullable = false, updatable = false)
    private UUID conversationId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ParticipantRole role;

    @Column(name = "joined_at", nullable = false)
    private Instant joinedAt;

    @Column(name = "left_at")
    private Instant leftAt;

    @Column(name = "last_read_seq", nullable = false)
    private long lastReadSeq;

    @Column(name = "last_delivered_seq", nullable = false)
    private long lastDeliveredSeq;

    @Column(name = "archived_at")
    private Instant archivedAt;

    @Column(nullable = false)
    private boolean muted;

    protected ConversationParticipant() {
    }

    public ConversationParticipant(UUID conversationId, UUID userId, ParticipantRole role, Instant now, long seenUpTo) {
        this.conversationId = conversationId;
        this.userId = userId;
        this.role = role;
        this.joinedAt = now;
        this.lastReadSeq = seenUpTo;
        this.lastDeliveredSeq = seenUpTo;
    }

    public boolean isActive() {
        return leftAt == null;
    }

    void leave(Instant now) {
        this.leftAt = now;
        this.role = ParticipantRole.MEMBER;
    }

    /** Back in the conversation; earlier messages count as read so the badge doesn't explode. */
    void rejoin(Instant now, long seenUpTo) {
        this.leftAt = null;
        this.joinedAt = now;
        this.archivedAt = null;
        this.lastReadSeq = Math.max(lastReadSeq, seenUpTo);
        this.lastDeliveredSeq = Math.max(lastDeliveredSeq, seenUpTo);
    }

    void promote() {
        this.role = ParticipantRole.ADMIN;
    }

    void setArchived(boolean archived, Instant now) {
        this.archivedAt = archived ? (archivedAt == null ? now : archivedAt) : null;
    }

    void setMuted(boolean muted) {
        this.muted = muted;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public UUID getUserId() {
        return userId;
    }

    public ParticipantRole getRole() {
        return role;
    }

    public Instant getJoinedAt() {
        return joinedAt;
    }

    public Instant getLeftAt() {
        return leftAt;
    }

    public long getLastReadSeq() {
        return lastReadSeq;
    }

    public long getLastDeliveredSeq() {
        return lastDeliveredSeq;
    }

    public boolean isArchived() {
        return archivedAt != null;
    }

    public boolean isMuted() {
        return muted;
    }
}
