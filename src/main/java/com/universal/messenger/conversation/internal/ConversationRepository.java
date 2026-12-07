package com.universal.messenger.conversation.internal;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ConversationRepository extends JpaRepository<Conversation, UUID> {

    Optional<Conversation> findByOrganizationIdAndDirectKey(UUID organizationId, String directKey);

    /**
     * One page of the viewer's conversations in an organization, most recent activity first.
     * Filters are always bound (no nullable parameters) so PostgreSQL can type them.
     */
    @Query(nativeQuery = true, value = """
            select c.id from conversations c
            join conversation_participants p
              on p.conversation_id = c.id and p.user_id = :userId and p.left_at is null
            where c.organization_id = :orgId and c.deleted_at is null
              -- an empty direct chat only shows for the person who opened it
              and (c.last_seq > 0 or c.created_by = :userId)
              and (p.archived_at is not null) = :archived
              and (:groupsOnly = false or c.type = 'GROUP')
              and (:unreadOnly = false or c.last_seq > p.last_read_seq)
              and (:search = '' or c.title ilike :search escape '\\'
                   or exists (select 1 from conversation_participants op join users u on u.id = op.user_id
                              where op.conversation_id = c.id and op.user_id <> :userId and op.left_at is null
                                and u.display_name ilike :search escape '\\'))
              and (:hasCursor = false or (c.last_activity_at, c.id) < (:cursorAt, :cursorId))
            order by c.last_activity_at desc, c.id desc
            limit :limit
            """)
    List<UUID> findPageIds(@Param("orgId") UUID orgId, @Param("userId") UUID userId, @Param("archived") boolean archived,
            @Param("groupsOnly") boolean groupsOnly, @Param("unreadOnly") boolean unreadOnly, @Param("search") String search,
            @Param("hasCursor") boolean hasCursor, @Param("cursorAt") Instant cursorAt, @Param("cursorId") UUID cursorId,
            @Param("limit") int limit);

    /** Conversations with unread messages, not archived and not muted (the navigation badge). */
    @Query(nativeQuery = true, value = """
            select count(*) from conversations c
            join conversation_participants p
              on p.conversation_id = c.id and p.user_id = :userId and p.left_at is null
            where c.organization_id = :orgId and c.deleted_at is null
              and p.archived_at is null and p.muted = false and c.last_seq > p.last_read_seq
            """)
    long countUnread(@Param("orgId") UUID orgId, @Param("userId") UUID userId);
}
