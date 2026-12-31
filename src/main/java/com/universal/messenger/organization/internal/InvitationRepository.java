package com.universal.messenger.organization.internal;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface InvitationRepository extends JpaRepository<Invitation, UUID> {

    Optional<Invitation> findByTokenHash(String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Invitation i where i.tokenHash = :hash")
    Optional<Invitation> findByTokenHashForUpdate(@Param("hash") String hash);

    @Query("""
            select i from Invitation i
            where i.organizationId = :orgId and i.acceptedAt is null and i.revokedAt is null
              and i.expiresAt > :now
            order by i.createdAt desc
            """)
    List<Invitation> findPending(@Param("orgId") UUID orgId, @Param("now") Instant now);

    @Query("""
            select i from Invitation i
            where i.organizationId = :orgId and i.email = :email and i.acceptedAt is null and i.revokedAt is null
            """)
    Optional<Invitation> findOpen(@Param("orgId") UUID orgId, @Param("email") String email);

    /** Usable invitations to an address, leaving out deleted organizations. */
    @Query("""
            select i from Invitation i, Organization o
            where o.id = i.organizationId and o.deletedAt is null
              and i.email = :email and i.acceptedAt is null and i.revokedAt is null and i.expiresAt > :now
            order by i.createdAt desc
            """)
    List<Invitation> findUsableByEmail(@Param("email") String email, @Param("now") Instant now);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Invitation i where i.id = :id")
    Optional<Invitation> findByIdForUpdate(@Param("id") UUID id);

    Optional<Invitation> findByIdAndOrganizationId(UUID id, UUID organizationId);
}
