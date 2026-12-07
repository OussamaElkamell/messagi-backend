package com.universal.messenger.conversation.internal;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ParticipantRepository extends JpaRepository<ConversationParticipant, UUID> {

    Optional<ConversationParticipant> findByConversationIdAndUserId(UUID conversationId, UUID userId);

    List<ConversationParticipant> findByConversationIdOrderByJoinedAtAsc(UUID conversationId);

    List<ConversationParticipant> findByConversationIdIn(Collection<UUID> conversationIds);

    @Query("select p.userId from ConversationParticipant p where p.conversationId = :conversationId and p.leftAt is null")
    List<UUID> findActiveUserIds(@Param("conversationId") UUID conversationId);

    @Query("""
            select p from ConversationParticipant p, Conversation c
            where c.id = p.conversationId and c.organizationId = :orgId and p.userId = :userId and p.leftAt is null
            """)
    List<ConversationParticipant> findActiveInOrganization(@Param("orgId") UUID orgId, @Param("userId") UUID userId);

    /**
     * Moves the read pointer forward (never back, never past the last message). Delivered
     * follows, since a read message was necessarily delivered. Bulk update: no version bump,
     * so concurrent receipts from several devices never conflict. Returns 0 when nothing moved.
     * The persistence context is deliberately not cleared (that would silently detach every entity
     * the caller still means to change): callers that read the row afterwards re-read it with
     * {@link ConversationLocks#reread}.
     */
    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            update conversation_participants p
            set last_read_seq = least(:seq, c.last_seq),
                last_delivered_seq = greatest(p.last_delivered_seq, least(:seq, c.last_seq)),
                updated_at = now()
            from conversations c
            where c.id = p.conversation_id and p.conversation_id = :conversationId and p.user_id = :userId
              and p.left_at is null and p.last_read_seq < least(:seq, c.last_seq)
            """)
    int advanceRead(@Param("conversationId") UUID conversationId, @Param("userId") UUID userId, @Param("seq") long seq);

    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            update conversation_participants p
            set last_delivered_seq = least(:seq, c.last_seq), updated_at = now()
            from conversations c
            where c.id = p.conversation_id and p.conversation_id = :conversationId and p.user_id = :userId
              and p.left_at is null and p.last_delivered_seq < least(:seq, c.last_seq)
            """)
    int advanceDelivered(@Param("conversationId") UUID conversationId, @Param("userId") UUID userId, @Param("seq") long seq);

    /** A new message brings archived conversations back to the inbox of its recipients. */
    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            update conversation_participants set archived_at = null, updated_at = now()
            where conversation_id = :conversationId and left_at is null and archived_at is not null
            """)
    int unarchiveAll(@Param("conversationId") UUID conversationId);
}
