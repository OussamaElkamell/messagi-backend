package com.universal.messenger.conversation.internal;

import com.universal.messenger.shared.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.util.UUID;

/** Metadata of an uploaded file; the bytes live in object storage under {@code objectKey}. */
@Entity
@Table(name = "message_attachments")
public class MessageAttachment extends BaseEntity {

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Column(name = "conversation_id", nullable = false, updatable = false)
    private UUID conversationId;

    @Column(name = "message_id")
    private UUID messageId;

    @Column(name = "uploader_user_id", updatable = false)
    private UUID uploaderUserId;

    @Column(name = "object_key", nullable = false, updatable = false, length = 512)
    private String objectKey;

    @Column(name = "file_name", nullable = false, updatable = false)
    private String fileName;

    @Column(name = "content_type", nullable = false, updatable = false, length = 127)
    private String contentType;

    @Column(name = "size_bytes", nullable = false, updatable = false)
    private long sizeBytes;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private AttachmentKind kind;

    @Column(updatable = false)
    private Integer width;

    @Column(updatable = false)
    private Integer height;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AttachmentStatus status;

    /** Set for voice messages only, together with {@link #waveform}. */
    @Column(name = "duration_ms", updatable = false)
    private Integer durationMs;

    @Column(updatable = false, length = 64)
    private String waveform;

    protected MessageAttachment() {
    }

    MessageAttachment(Conversation conversation, UUID uploaderUserId, String fileName, String contentType, long sizeBytes,
            AttachmentKind kind, Integer width, Integer height) {
        this.organizationId = conversation.getOrganizationId();
        this.conversationId = conversation.getId();
        this.uploaderUserId = uploaderUserId;
        // Server-generated key: no user input, so no path tricks.
        this.objectKey = "orgs/" + organizationId + "/conversations/" + conversationId + "/" + getId();
        this.fileName = fileName;
        this.contentType = contentType;
        this.sizeBytes = sizeBytes;
        this.kind = kind;
        this.width = width;
        this.height = height;
        this.status = AttachmentStatus.PENDING;
    }

    /** The same file for a message in another conversation; the bytes are copied to its own key. */
    MessageAttachment copyTo(Conversation target, UUID userId, UUID newMessageId) {
        MessageAttachment copy = new MessageAttachment(target, userId, fileName, contentType, sizeBytes, kind, width, height);
        copy.durationMs = durationMs;
        copy.waveform = waveform;
        copy.status = AttachmentStatus.READY;
        copy.messageId = newMessageId;
        return copy;
    }

    void voice(int newDurationMs, String newWaveform) {
        this.durationMs = newDurationMs;
        this.waveform = newWaveform;
    }

    void markReady() {
        this.status = AttachmentStatus.READY;
    }

    void attachTo(UUID messageId) {
        this.messageId = messageId;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public UUID getMessageId() {
        return messageId;
    }

    public UUID getUploaderUserId() {
        return uploaderUserId;
    }

    public String getObjectKey() {
        return objectKey;
    }

    public String getFileName() {
        return fileName;
    }

    public String getContentType() {
        return contentType;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public AttachmentKind getKind() {
        return kind;
    }

    public Integer getWidth() {
        return width;
    }

    public Integer getHeight() {
        return height;
    }

    public boolean isVoice() {
        return durationMs != null;
    }

    public Integer getDurationMs() {
        return durationMs;
    }

    public String getWaveform() {
        return waveform;
    }

    public AttachmentStatus getStatus() {
        return status;
    }
}
