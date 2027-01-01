package com.universal.messenger.conversation.internal;

import com.universal.messenger.shared.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** One person's part in a {@link GroupCall}. */
@Entity
@Table(name = "group_call_members")
public class GroupCallMember extends BaseEntity {

    @Column(name = "call_id", nullable = false, updatable = false)
    private UUID callId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private GroupCallState state;

    @Column(length = 64)
    private String device;

    @Column(name = "joined_at")
    private Instant joinedAt;

    protected GroupCallMember() {
    }

    GroupCallMember(UUID callId, UUID userId, GroupCallState state) {
        this.callId = callId;
        this.userId = userId;
        this.state = state;
    }

    void join(String device, Instant now) {
        this.state = GroupCallState.JOINED;
        this.device = device;
        this.joinedAt = now;
    }

    void become(GroupCallState state) {
        this.state = state;
    }

    boolean is(GroupCallState state) {
        return this.state == state;
    }

    boolean holds(String device) {
        return state == GroupCallState.JOINED && this.device.equals(device);
    }

    public UUID getCallId() {
        return callId;
    }

    public UUID getUserId() {
        return userId;
    }

    public GroupCallState getState() {
        return state;
    }

    public String getDevice() {
        return device;
    }

    public Instant getJoinedAt() {
        return joinedAt;
    }
}
