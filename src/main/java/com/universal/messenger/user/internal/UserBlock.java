package com.universal.messenger.user.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

/** {@code blockerId} no longer wants to receive direct messages from {@code blockedId}. */
@Entity
@Immutable
@Table(name = "user_blocks")
public class UserBlock {

    @EmbeddedId
    private Key id;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected UserBlock() {
    }

    public UserBlock(UUID blockerId, UUID blockedId, Instant createdAt) {
        this.id = new Key(blockerId, blockedId);
        this.createdAt = createdAt;
    }

    public Key getId() {
        return id;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    @Embeddable
    public record Key(
            @Column(name = "blocker_id", nullable = false) UUID blockerId,
            @Column(name = "blocked_id", nullable = false) UUID blockedId) implements Serializable {
    }
}
