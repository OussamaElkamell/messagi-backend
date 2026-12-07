package com.universal.messenger.organization.internal;

import com.universal.messenger.organization.Membership;
import com.universal.messenger.organization.OrganizationAccess;
import com.universal.messenger.organization.OrganizationMemberRemoved;
import com.universal.messenger.organization.OrganizationRole;
import com.universal.messenger.shared.audit.AuditEvent;
import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.user.UserService;
import com.universal.messenger.user.UserSummary;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MemberService {

    private final OrganizationMemberRepository members;
    private final OrganizationAccess access;
    private final UserService users;
    private final ApplicationEventPublisher events;

    MemberService(OrganizationMemberRepository members, OrganizationAccess access, UserService users,
            ApplicationEventPublisher events) {
        this.members = members;
        this.access = access;
        this.users = users;
        this.events = events;
    }

    @Transactional(readOnly = true)
    public List<MemberView> list(UUID orgId, UUID userId) {
        access.requireMember(orgId, userId);
        List<OrganizationMember> list = members.findByOrganizationIdOrderByCreatedAtAsc(orgId);
        Map<UUID, UserSummary> profiles = users.getSummaries(list.stream().map(OrganizationMember::getUserId).toList());
        return list.stream()
                .filter(m -> profiles.containsKey(m.getUserId()))
                .map(m -> MemberView.of(m, profiles.get(m.getUserId())))
                .toList();
    }

    @Transactional
    public MemberView changeRole(UUID orgId, UUID actorId, UUID memberId, OrganizationRole newRole) {
        Membership actor = access.requireRole(orgId, actorId, OrganizationRole.ADMIN);
        OrganizationMember target = loadMember(orgId, memberId);
        if (target.getUserId().equals(actorId)) {
            throw ApiException.badRequest("cannot_change_own_role", "You cannot change your own role");
        }
        if (newRole == OrganizationRole.OWNER) {
            throw ApiException.badRequest("owner_role_not_assignable", "The owner role cannot be assigned");
        }
        if (!actor.role().outranks(target.getRole()) || !actor.role().outranks(newRole)) {
            throw ApiException.forbidden("insufficient_role", "You can only manage members and roles below your own");
        }
        OrganizationRole previous = target.getRole();
        target.changeRole(newRole);
        events.publishEvent(AuditEvent.ofOrganization(orgId, actorId, "member.role_changed", "member", target.getId(),
                Map.of("userId", target.getUserId().toString(), "from", previous.name(), "to", newRole.name())));
        UserSummary profile = users.getSummaries(List.of(target.getUserId())).get(target.getUserId());
        return MemberView.of(target, profile);
    }

    /** Removes a member, or lets a member leave when they target themselves. */
    @Transactional
    public void remove(UUID orgId, UUID actorId, UUID memberId) {
        Membership actor = access.requireMember(orgId, actorId);
        OrganizationMember target = loadMember(orgId, memberId);
        boolean leaving = target.getUserId().equals(actorId);
        if (leaving) {
            if (target.getRole() == OrganizationRole.OWNER) {
                throw ApiException.badRequest("owner_cannot_leave",
                        "The owner cannot leave the organization. Delete it instead.");
            }
        } else if (!actor.role().atLeast(OrganizationRole.ADMIN) || !actor.role().outranks(target.getRole())) {
            throw ApiException.forbidden("insufficient_role", "You can only remove members below your own role");
        }
        members.delete(target);
        events.publishEvent(new OrganizationMemberRemoved(orgId, target.getUserId(), actorId));
        events.publishEvent(AuditEvent.ofOrganization(orgId, actorId, leaving ? "member.left" : "member.removed",
                "member", target.getId(), Map.of("userId", target.getUserId().toString(), "role", target.getRole().name())));
    }

    private OrganizationMember loadMember(UUID orgId, UUID memberId) {
        return members.findByIdAndOrganizationId(memberId, orgId)
                .orElseThrow(() -> ApiException.notFound("member_not_found", "Member not found"));
    }

    public record MemberView(UUID id, UUID userId, String displayName, String email, String avatarUrl,
            OrganizationRole role, Instant joinedAt) {
        static MemberView of(OrganizationMember m, UserSummary u) {
            return new MemberView(m.getId(), m.getUserId(), u.displayName(), u.email(), u.avatarUrl(), m.getRole(),
                    m.getCreatedAt());
        }
    }
}
