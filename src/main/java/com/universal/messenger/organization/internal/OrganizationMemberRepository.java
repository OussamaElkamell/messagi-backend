package com.universal.messenger.organization.internal;

import com.universal.messenger.organization.OrganizationRole;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrganizationMemberRepository extends JpaRepository<OrganizationMember, UUID> {

    /** Membership in a live (not soft-deleted) organization. */
    @Query("""
            select m from OrganizationMember m, Organization o
            where o.id = m.organizationId and m.organizationId = :orgId and m.userId = :userId
              and o.deletedAt is null
            """)
    Optional<OrganizationMember> findActiveMembership(@Param("orgId") UUID orgId, @Param("userId") UUID userId);

    @Query("""
            select new com.universal.messenger.organization.internal.OrganizationMemberRepository$OrgWithRole(o, m.role)
            from OrganizationMember m, Organization o
            where o.id = m.organizationId and m.userId = :userId and o.deletedAt is null
            order by lower(o.name)
            """)
    List<OrgWithRole> findOrganizationsOfUser(@Param("userId") UUID userId);

    List<OrganizationMember> findByOrganizationIdOrderByCreatedAtAsc(UUID organizationId);

    Optional<OrganizationMember> findByIdAndOrganizationId(UUID id, UUID organizationId);

    boolean existsByOrganizationIdAndUserId(UUID organizationId, UUID userId);

    long countByUserIdAndRole(UUID userId, OrganizationRole role);

    /** Which of {@code userIds} are members of a live organization {@code orgId}. */
    @Query("""
            select m.userId from OrganizationMember m, Organization o
            where o.id = m.organizationId and m.organizationId = :orgId and m.userId in :userIds
              and o.deletedAt is null
            """)
    List<UUID> findMemberUserIds(@Param("orgId") UUID orgId, @Param("userIds") Collection<UUID> userIds);

    @Query("""
            select m.organizationId from OrganizationMember m, Organization o
            where o.id = m.organizationId and m.userId = :userId and o.deletedAt is null
            """)
    List<UUID> findOrganizationIdsOfUser(@Param("userId") UUID userId);

    record OrgWithRole(Organization organization, OrganizationRole role) {
    }
}
