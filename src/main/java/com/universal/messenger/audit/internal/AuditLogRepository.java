package com.universal.messenger.audit.internal;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuditLogRepository extends JpaRepository<AuditLog, UUID> {

    @Query("""
            select a from AuditLog a where a.organizationId = :orgId
            order by a.createdAt desc, a.id desc
            """)
    List<AuditLog> firstPage(@Param("orgId") UUID orgId, Limit limit);

    /** Keyset pagination: rows strictly older than the cursor position. */
    @Query("""
            select a from AuditLog a
            where a.organizationId = :orgId
              and (a.createdAt < :ts or (a.createdAt = :ts and a.id < :id))
            order by a.createdAt desc, a.id desc
            """)
    List<AuditLog> pageAfter(@Param("orgId") UUID orgId, @Param("ts") Instant ts, @Param("id") UUID id, Limit limit);

    List<AuditLog> findByActorUserIdOrderByCreatedAtDesc(UUID actorUserId, Limit limit);
}
