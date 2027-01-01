package com.universal.messenger.conversation.internal;

import com.universal.messenger.conversation.internal.Views.AttachmentView;
import com.universal.messenger.shared.api.Cursor;
import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.shared.ratelimit.RateLimiter;
import com.universal.messenger.storage.ObjectStorage;
import com.universal.messenger.storage.StoredObject;
import com.universal.messenger.storage.UploadTarget;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Two-step uploads straight to object storage:
 * <ol>
 *   <li>{@link #prepare}: checks type and size, records a PENDING attachment, returns a short-lived signed upload URL;</li>
 *   <li>the browser PUTs the bytes to storage;</li>
 *   <li>{@link #complete}: verifies the stored object (exists, exact size, real file signature) and marks it READY.</li>
 * </ol>
 * READY attachments are then claimed by exactly one message sent by the uploader in the same conversation.
 */
@Service
public class AttachmentService {

    private static final Logger log = LoggerFactory.getLogger(AttachmentService.class);
    private static final Duration ABANDONED_AFTER = Duration.ofHours(24);

    private final ConversationGuard guard;
    private final AttachmentRepository attachments;
    private final AttachmentPolicy policy;
    private final AttachmentProperties props;
    private final ObjectStorage storage;
    private final ViewAssembler views;
    private final RateLimiter rateLimiter;

    AttachmentService(ConversationGuard guard, AttachmentRepository attachments, AttachmentPolicy policy,
            AttachmentProperties props, ObjectStorage storage, ViewAssembler views, RateLimiter rateLimiter) {
        this.guard = guard;
        this.attachments = attachments;
        this.policy = policy;
        this.props = props;
        this.storage = storage;
        this.views = views;
        this.rateLimiter = rateLimiter;
    }

    @Transactional
    public Prepared prepare(UUID userId, UUID conversationId, String fileName, String contentType, long size,
            Integer width, Integer height, Voice voice) {
        ConversationGuard.Access access = guard.require(conversationId, userId);
        rateLimiter.check("attachment-upload", userId.toString(), 60, Duration.ofMinutes(10));
        AttachmentPolicy.Accepted accepted = policy.accept(contentType, size);
        if (voice != null && accepted.kind() != AttachmentKind.AUDIO) {
            throw ApiException.badRequest("not_audio", "A voice message must be an audio recording");
        }
        boolean visual = accepted.kind() == AttachmentKind.IMAGE || accepted.kind() == AttachmentKind.VIDEO;
        MessageAttachment attachment = new MessageAttachment(access.conversation(), userId,
                AttachmentPolicy.sanitizeFileName(fileName), accepted.contentType(), size, accepted.kind(),
                visual ? positiveOrNull(width) : null, visual ? positiveOrNull(height) : null);
        if (voice != null) {
            attachment.voice(voice.durationMs(), voice.waveform());
        }
        attachments.save(attachment);
        UploadTarget upload = storage.presignUpload(attachment.getObjectKey(), attachment.getContentType(), size, props.uploadUrlTtl());
        return new Prepared(views.attachment(attachment), upload);
    }

    @Transactional
    public AttachmentView complete(UUID userId, UUID attachmentId) {
        MessageAttachment attachment = attachments.findById(attachmentId)
                .filter(a -> userId.equals(a.getUploaderUserId()))
                .orElseThrow(() -> ApiException.notFound("attachment_not_found", "File not found"));
        guard.require(attachment.getConversationId(), userId);
        if (attachment.getStatus() == AttachmentStatus.READY) {
            return views.attachment(attachment);
        }
        Optional<StoredObject> stored = storage.stat(attachment.getObjectKey());
        if (stored.isEmpty()) {
            throw ApiException.conflict("upload_incomplete", "The file hasn't finished uploading");
        }
        byte[] head = storage.readHead(attachment.getObjectKey(), AttachmentPolicy.SIGNATURE_BYTES);
        if (stored.get().size() != attachment.getSizeBytes() || !policy.signatureMatches(attachment.getContentType(), head)) {
            storage.delete(attachment.getObjectKey());
            attachments.delete(attachment);
            throw ApiException.badRequest("invalid_file", "The file's content doesn't match its type");
        }
        attachment.markReady();
        return views.attachment(attachment);
    }

    /** Shared photos/videos or files of a conversation, newest first. */
    @Transactional(readOnly = true)
    public SharedPage shared(UUID userId, UUID conversationId, Set<AttachmentKind> kinds, String cursor, int limit) {
        guard.require(conversationId, userId);
        int size = Math.max(1, Math.min(limit, 100));
        Cursor after = cursor == null || cursor.isBlank() ? null : Cursor.decode(cursor);
        Set<AttachmentKind> wanted = kinds == null || kinds.isEmpty() ? EnumSet.allOf(AttachmentKind.class) : kinds;
        List<MessageAttachment> page = attachments.findShared(conversationId, wanted, after != null,
                after == null ? Instant.EPOCH : after.timestamp(), after == null ? new UUID(0, 0) : after.id(),
                Limit.of(size + 1));
        boolean hasMore = page.size() > size;
        List<MessageAttachment> slice = hasMore ? page.subList(0, size) : page;
        String next = hasMore ? new Cursor(slice.get(slice.size() - 1).getCreatedAt(), slice.get(slice.size() - 1).getId()).encode() : null;
        return new SharedPage(slice.stream().map(views::attachment).toList(), next);
    }

    /** Removes uploads that were never sent (both the row and the stored bytes). */
    @Scheduled(fixedDelay = 3_600_000, initialDelay = 300_000)
    @Transactional
    public void removeAbandoned() {
        List<MessageAttachment> abandoned = attachments.findByMessageIdIsNullAndCreatedAtBefore(
                Instant.now().minus(ABANDONED_AFTER), Limit.of(500));
        for (MessageAttachment a : abandoned) {
            try {
                storage.delete(a.getObjectKey());
            } catch (RuntimeException e) {
                log.warn("Could not delete abandoned upload {}: {}", a.getObjectKey(), e.getMessage());
                continue;
            }
            attachments.delete(a);
        }
        if (!abandoned.isEmpty()) {
            log.info("Removed {} abandoned uploads", abandoned.size());
        }
    }

    private static Integer positiveOrNull(Integer v) {
        return v != null && v > 0 && v <= 20_000 ? v : null;
    }

    /** A recording made in the app: its length, and its loudness over time as digits 0-9. */
    public record Voice(int durationMs, String waveform) {
    }

    public record Prepared(AttachmentView attachment, UploadTarget upload) {
    }

    public record SharedPage(List<AttachmentView> attachments, String nextCursor) {
    }
}
