package com.universal.messenger.conversation.internal;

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

    /** The latest message of each conversation, for list previews. */
    @Query(nativeQuery = true, value = """
            select m.* from messages m
            join conversations c on c.id = m.conversation_id and m.seq = c.last_seq
            where c.id in (:conversationIds)
            """)
    List<Message> findLastMessages(@Param("conversationIds") Collection<UUID> conversationIds);
}
