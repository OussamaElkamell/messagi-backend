package com.universal.messenger.conversation.internal;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MessageRepository extends JpaRepository<Message, UUID> {

    /** Older history, newest first (scrolling up). */
    List<Message> findByConversationIdAndSeqLessThanOrderBySeqDesc(UUID conversationId, long seq, Limit limit);

    /** Newer messages, oldest first (catching up after a reconnect). */
    List<Message> findByConversationIdAndSeqGreaterThanOrderBySeqAsc(UUID conversationId, long seq, Limit limit);

    Optional<Message> findBySenderUserIdAndClientMessageId(UUID senderUserId, String clientMessageId);

    Optional<Message> findByIdAndConversationId(UUID id, UUID conversationId);

    List<Message> findByConversationIdAndPinnedAtIsNotNullOrderByPinnedAtDesc(UUID conversationId);

    /**
     * One page of the viewer's messages whose text, or an attached file's name, contains the pattern.
     * The two sources are separate subqueries so that each can use its trigram index.
     */
    @Query(nativeQuery = true, value = """
            select m.id from messages m
            join conversations c on c.id = m.conversation_id and c.deleted_at is null
            join conversation_participants p on p.conversation_id = c.id and p.user_id = :userId and p.left_at is null
            where m.organization_id = :orgId and m.kind = 'USER' and m.deleted_at is null
              and (:everywhere = true or m.conversation_id = :conversationId)
              and m.id in (
                    select t.id from messages t
                    where t.organization_id = :orgId and t.deleted_at is null and t.body ilike :pattern escape '\\'
                    union
                    select a.message_id from message_attachments a
                    where a.organization_id = :orgId and a.message_id is not null and a.duration_ms is null
                      and a.file_name ilike :pattern escape '\\')
              and (:hasCursor = false or (m.created_at, m.id) < (:cursorAt, :cursorId))
            order by m.created_at desc, m.id desc
            limit :limit
            """)
    List<UUID> search(@Param("orgId") UUID orgId, @Param("userId") UUID userId, @Param("pattern") String pattern,
            @Param("everywhere") boolean everywhere, @Param("conversationId") UUID conversationId,
            @Param("hasCursor") boolean hasCursor, @Param("cursorAt") Instant cursorAt, @Param("cursorId") UUID cursorId,
            @Param("limit") int limit);

    /** The latest message of each conversation, for list previews. */
    @Query(nativeQuery = true, value = """
            select m.* from messages m
            join conversations c on c.id = m.conversation_id and m.seq = c.last_seq
            where c.id in (:conversationIds)
            """)
    List<Message> findLastMessages(@Param("conversationIds") Collection<UUID> conversationIds);
}
