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

    public AttachmentStatus getStatus() {
        return status;
    }
}
