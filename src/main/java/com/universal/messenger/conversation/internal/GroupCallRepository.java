package com.universal.messenger.conversation.internal;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupCallRepository extends JpaRepository<GroupCall, UUID> {

    Optional<GroupCall> findByConversationIdAndEndedAtIsNull(UUID conversationId);

    /** Read without loading the call, so that it is loaded only once the conversation is locked. */
    @Query("select c.conversationId from GroupCall c where c.id = :callId")
    Optional<UUID> findConversationId(@Param("callId") UUID callId);

    @Query("select c.id from GroupCall c where c.endedAt is null")
    List<UUID> findLiveIds();

    /** Live calls of the groups this person is in, whether or not they joined. */
    @Query("""
            select c from GroupCall c, ConversationParticipant p
            where c.endedAt is null and p.conversationId = c.conversationId and p.userId = :userId and p.leftAt is null
            """)
    List<GroupCall> findLiveFor(@Param("userId") UUID userId);

    /** Who among these people is in (or, with RINGING, being called into) a live group call. */
    @Query("""
            select m.userId from GroupCallMember m, GroupCall c
            where c.id = m.callId and c.endedAt is null and m.userId in :userIds and m.state in :states
            """)
    List<UUID> findBusy(@Param("userIds") Collection<UUID> userIds, @Param("states") Collection<GroupCallState> states);
}
