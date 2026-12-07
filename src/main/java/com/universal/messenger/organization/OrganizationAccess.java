package com.universal.messenger.organization;

import com.universal.messenger.organization.internal.OrganizationMemberRepository;
import com.universal.messenger.shared.error.ApiException;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The single gate for tenant isolation. Every organization-scoped operation in every module
 * calls this with the organization id from the request and the authenticated user id from
 * the verified token. Ids sent by the client are never trusted on their own.
 * <p>
 * A non-member gets 404 rather than 403, so the existence of other tenants is not revealed.
 */
@Service
public class OrganizationAccess {

    private final OrganizationMemberRepository members;

    OrganizationAccess(OrganizationMemberRepository members) {
        this.members = members;
    }

    @Transactional(readOnly = true)
    public Membership requireMember(UUID organizationId, UUID userId) {
        return members.findActiveMembership(organizationId, userId)
                .map(m -> new Membership(m.getOrganizationId(), m.getUserId(), m.getId(), m.getRole()))
                .orElseThrow(() -> ApiException.notFound("organization_not_found", "Organization not found"));
    }

    /** Which of {@code userIds} are members of the organization (the rest are silently dropped). */
    @Transactional(readOnly = true)
    public Set<UUID> memberUserIds(UUID organizationId, Collection<UUID> userIds) {
        if (userIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(members.findMemberUserIds(organizationId, userIds));
    }

    /** Organizations the user currently belongs to. */
    @Transactional(readOnly = true)
    public List<UUID> organizationIdsOf(UUID userId) {
        return members.findOrganizationIdsOfUser(userId);
    }

    @Transactional(readOnly = true)
    public Membership requireRole(UUID organizationId, UUID userId, OrganizationRole minimum) {
        Membership membership = requireMember(organizationId, userId);
        if (!membership.role().atLeast(minimum)) {
            throw ApiException.forbidden("insufficient_role",
                    "This action requires the " + minimum.name().toLowerCase() + " role or higher");
        }
        return membership;
    }
}
