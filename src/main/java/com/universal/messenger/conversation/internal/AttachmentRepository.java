package com.universal.messenger.conversation.internal;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AttachmentRepository extends JpaRepository<MessageAttachment, UUID> {

    List<MessageAttachment> findByMessageIdInOrderByCreatedAtAsc(Collection<UUID> messageIds);

    List<MessageAttachment> findByMessageId(UUID messageId);

    /** Shared media/files of a conversation, newest first, keyset-paginated on (createdAt, id). */
    @Query("""
            select a from MessageAttachment a
            where a.conversationId = :conversationId and a.messageId is not null and a.kind in :kinds
              and (:hasCursor = false or a.createdAt < :cursorAt or (a.createdAt = :cursorAt and a.id < :cursorId))
            order by a.createdAt desc, a.id desc
            """)
    List<MessageAttachment> findShared(@Param("conversationId") UUID conversationId,
            @Param("kinds") Collection<AttachmentKind> kinds, @Param("hasCursor") boolean hasCursor,
            @Param("cursorAt") Instant cursorAt, @Param("cursorId") UUID cursorId, Limit limit);

    /** Uploads never attached to a message (abandoned composer, failed send). */
    List<MessageAttachment> findByMessageIdIsNullAndCreatedAtBefore(Instant before, Limit limit);
}
