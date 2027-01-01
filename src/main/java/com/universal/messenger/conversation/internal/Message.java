package com.universal.messenger.conversation.internal;

import com.universal.messenger.shared.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.ColumnTransformer;

/** A message. Deletion keeps a tombstone (seq stays, content goes) so history and receipts stay consistent. */
@Entity
@Table(name = "messages")
public class Message extends BaseEntity {

    @Column(name = "conversation_id", nullable = false, updatable = false)
    private UUID conversationId;

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Column(nullable = false, updatable = false)
    private long seq;

    @Column(name = "sender_user_id", updatable = false)
    private UUID senderUserId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private MessageKind kind;

    @Column(columnDefinition = "text")
    private String body;

    @Column(name = "system_event", updatable = false, length = 32)
    private String systemEvent;

    @Column(name = "system_data", updatable = false, columnDefinition = "jsonb")
    @ColumnTransformer(write = "?::jsonb")
    private String systemData;

    @Column(name = "reply_to_id", updatable = false)
    private UUID replyToId;

    @Column(name = "client_message_id", updatable = false, length = 64)
    private String clientMessageId;

    @Column(name = "edited_at")
    private Instant editedAt;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(nullable = false, updatable = false)
    private boolean forwarded;

    @Column(name = "pinned_at")
    private Instant pinnedAt;

    @Column(name = "pinned_by")
    private UUID pinnedBy;

    protected Message() {
    }

    static Message user(Conversation conversation, long seq, UUID senderId, String body, UUID replyToId, String clientMessageId) {
        Message m = new Message();
        m.conversationId = conversation.getId();
        m.organizationId = conversation.getOrganizationId();
        m.seq = seq;
        m.senderUserId = senderId;
        m.kind = MessageKind.USER;
        m.body = body;
        m.replyToId = replyToId;
        m.clientMessageId = clientMessageId;
        return m;
    }

    static Message forwarded(Conversation conversation, long seq, UUID senderId, String body, String clientMessageId) {
        Message m = user(conversation, seq, senderId, body, null, clientMessageId);
        m.forwarded = true;
        return m;
    }

    static Message system(Conversation conversation, long seq, UUID actorId, String event, String dataJson) {
        Message m = new Message();
        m.conversationId = conversation.getId();
        m.organizationId = conversation.getOrganizationId();
        m.seq = seq;
        m.senderUserId = actorId;
        m.kind = MessageKind.SYSTEM;
        m.systemEvent = event;
        m.systemData = dataJson;
        return m;
    }

    void edit(String newBody, Instant now) {
        this.body = newBody;
        this.editedAt = now;
    }

    void delete(Instant now) {
        this.body = null;
        this.deletedAt = now;
        unpin();
    }

    void pin(UUID userId, Instant now) {
        this.pinnedAt = now;
        this.pinnedBy = userId;
    }

    void unpin() {
        this.pinnedAt = null;
        this.pinnedBy = null;
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public long getSeq() {
        return seq;
    }

    public UUID getSenderUserId() {
        return senderUserId;
    }

    public MessageKind getKind() {
        return kind;
    }

    public String getBody() {
        return body;
    }

    public String getSystemEvent() {
        return systemEvent;
    }

    public String getSystemData() {
        return systemData;
    }

    public UUID getReplyToId() {
        return replyToId;
    }

    public String getClientMessageId() {
        return clientMessageId;
    }

    public Instant getEditedAt() {
        return editedAt;
    }

    public Instant getDeletedAt() {
        return deletedAt;
    }

    public boolean isForwarded() {
        return forwarded;
    }

    public Instant getPinnedAt() {
        return pinnedAt;
    }
}
