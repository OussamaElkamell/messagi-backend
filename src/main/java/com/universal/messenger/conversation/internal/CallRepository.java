package com.universal.messenger.conversation.internal;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CallRepository extends JpaRepository<Call, UUID> {

    /** Live calls (ringing or active) that involve any of these users. */
    @Query("""
            select c from Call c
            where c.status <> com.universal.messenger.conversation.internal.CallStatus.ENDED
              and (c.callerId in :userIds or c.calleeId in :userIds)
            order by c.createdAt desc
            """)
    List<Call> findLiveInvolving(@Param("userIds") List<UUID> userIds);

    @Query("""
            select c from Call c
            where c.status = com.universal.messenger.conversation.internal.CallStatus.RINGING and c.createdAt < :before
            """)
    List<Call> findRingingSince(@Param("before") Instant before);

    @Query("select c from Call c where c.status = com.universal.messenger.conversation.internal.CallStatus.ACTIVE")
    List<Call> findActive();

    Optional<Call> findFirstByConversationIdAndStatusNot(UUID conversationId, CallStatus status);
}
