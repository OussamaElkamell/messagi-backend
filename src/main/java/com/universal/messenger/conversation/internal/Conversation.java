package com.universal.messenger.conversation.internal;

import com.universal.messenger.shared.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.SQLRestriction;

@Entity
@Table(name = "conversations")
@SQLRestriction("deleted_at IS NULL")
public class Conversation extends BaseEntity {

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private ConversationType type;

    @Column(length = 120)
    private String title;

    @Column(name = "direct_key", updatable = false, length = 80)
    private String directKey;

    @Column(name = "created_by", updatable = false)
    private UUID createdBy;

    @Column(name = "last_seq", nullable = false)
    private long lastSeq;

    @Column(name = "last_activity_at", nullable = false)
    private Instant lastActivityAt;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    protected Conversation() {
    }

    private Conversation(UUID organizationId, ConversationType type, String title, String directKey, UUID createdBy, Instant now) {
        this.organizationId = organizationId;
        this.type = type;
        this.title = title;
        this.directKey = directKey;
        this.createdBy = createdBy;
        this.lastActivityAt = now;
    }

    public static Conversation direct(UUID organizationId, UUID a, UUID b, UUID createdBy, Instant now) {
        return new Conversation(organizationId, ConversationType.DIRECT, null, directKey(a, b), createdBy, now);
    }

    public static Conversation group(UUID organizationId, String title, UUID createdBy, Instant now) {
        return new Conversation(organizationId, ConversationType.GROUP, title, null, createdBy, now);
    }

    /** One key per unordered pair of users. */
    public static String directKey(UUID a, UUID b) {
        return a.compareTo(b) < 0 ? a + ":" + b : b + ":" + a;
    }

    /** Allocates the next message sequence number. Call only while holding the row lock. */
    long allocateSeq(Instant now) {
        lastSeq++;
        lastActivityAt = now;
        return lastSeq;
    }

    void rename(String newTitle) {
        this.title = newTitle;
    }

    public boolean isGroup() {
        return type == ConversationType.GROUP;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public ConversationType getType() {
        return type;
    }

    public String getTitle() {
        return title;
    }

    public UUID getCreatedBy() {
        return createdBy;
    }

    public long getLastSeq() {
        return lastSeq;
    }

    public Instant getLastActivityAt() {
        return lastActivityAt;
    }
}
