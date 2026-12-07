package com.universal.messenger.organization.internal;

import com.universal.messenger.notification.EmailService;
import com.universal.messenger.organization.Membership;
import com.universal.messenger.organization.OrganizationAccess;
import com.universal.messenger.organization.OrganizationRole;
import com.universal.messenger.organization.internal.OrganizationService.OrganizationView;
import com.universal.messenger.shared.AppProperties;
import com.universal.messenger.shared.audit.AuditEvent;
import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.shared.ratelimit.RateLimiter;
import com.universal.messenger.shared.security.Tokens;
import com.universal.messenger.user.UserAccount;
import com.universal.messenger.user.UserService;
import com.universal.messenger.user.UserSummary;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InvitationService {

    private final InvitationRepository invitations;
    private final OrganizationMemberRepository members;
    private final OrganizationService organizations;
    private final OrganizationAccess access;
    private final UserService users;
    private final EmailService email;
    private final RateLimiter rateLimiter;
    private final ApplicationEventPublisher events;
    private final AppProperties props;

    InvitationService(InvitationRepository invitations, OrganizationMemberRepository members,
            OrganizationService organizations, OrganizationAccess access, UserService users, EmailService email,
            RateLimiter rateLimiter, ApplicationEventPublisher events, AppProperties props) {
        this.invitations = invitations;
        this.members = members;
        this.organizations = organizations;
        this.access = access;
        this.users = users;
        this.email = email;
        this.rateLimiter = rateLimiter;
        this.events = events;
        this.props = props;
    }

    @Transactional(readOnly = true)
    public List<InvitationView> listPending(UUID orgId, UUID actorId) {
        access.requireRole(orgId, actorId, OrganizationRole.ADMIN);
        return invitations.findPending(orgId, Instant.now()).stream().map(InvitationView::of).toList();
    }

    @Transactional
    public InvitationView invite(UUID orgId, UUID actorId, String emailAddress, OrganizationRole role) {
        Membership actor = access.requireRole(orgId, actorId, OrganizationRole.ADMIN);
        if (role == OrganizationRole.OWNER || !actor.role().outranks(role)) {
            throw ApiException.forbidden("insufficient_role", "You can only invite people to roles below your own");
        }
        rateLimiter.check("invite-org", orgId.toString(), 50, Duration.ofHours(1));
        String normalized = emailAddress.strip().toLowerCase(Locale.ROOT);
        users.findByEmail(normalized).ifPresent(existing -> {
            if (members.existsByOrganizationIdAndUserId(orgId, existing.id())) {
                throw ApiException.conflict("already_member", "This person is already a member");
            }
        });
        Instant now = Instant.now();
        invitations.findOpen(orgId, normalized).ifPresent(open -> {
            if (open.isUsable(now)) {
                throw ApiException.conflict("invitation_pending", "An invitation is already pending for this email");
            }
            open.revoke(now); // expired: replace it
            invitations.flush();
        });
        String raw = Tokens.generate();
        Invitation invitation = invitations.save(new Invitation(orgId, normalized, role, Tokens.sha256Hex(raw), actorId,
                now.plus(props.invitations().ttl())));
        Organization org = organizations.load(orgId);
        UserAccount inviter = users.getAccount(actorId);
        email.sendInvitation(normalized, org.getName(), inviter.displayName(), role.name(),
                props.web().baseUrl() + "/invite?token=" + URLEncoder.encode(raw, StandardCharsets.UTF_8));
        events.publishEvent(AuditEvent.ofOrganization(orgId, actorId, "invitation.created", "invitation",
                invitation.getId(), Map.of("email", normalized, "role", role.name())));
        return InvitationView.of(invitation);
    }

    @Transactional
    public void revoke(UUID orgId, UUID actorId, UUID invitationId) {
        access.requireRole(orgId, actorId, OrganizationRole.ADMIN);
        Invitation invitation = invitations.findByIdAndOrganizationId(invitationId, orgId)
                .filter(Invitation::isOpen)
                .orElseThrow(() -> ApiException.notFound("invitation_not_found", "Invitation not found"));
        invitation.revoke(Instant.now());
        events.publishEvent(AuditEvent.ofOrganization(orgId, actorId, "invitation.revoked", "invitation",
                invitationId, Map.of("email", invitation.getEmail())));
    }

    /** What the invitee sees before accepting. Requires only the secret token. */
    @Transactional(readOnly = true)
    public InvitationPreview preview(String rawToken) {
        Invitation invitation = invitations.findByTokenHash(Tokens.sha256Hex(rawToken))
                .filter(i -> i.isUsable(Instant.now()))
                .orElseThrow(InvitationService::invalid);
        Organization org = organizations.load(invitation.getOrganizationId());
        String inviter = invitation.getInvitedByUserId() == null ? null
                : users.getSummaries(List.of(invitation.getInvitedByUserId())).values().stream()
                        .map(UserSummary::displayName).findFirst().orElse(null);
        return new InvitationPreview(org.getName(), invitation.getEmail(), invitation.getRole(), inviter,
                invitation.getExpiresAt());
    }

    /**
     * Accepts an invitation. The signed-in user must own the invited address and have verified
     * it, so a leaked link cannot be used by someone else.
     */
    @Transactional
    public OrganizationView accept(String rawToken, UUID userId) {
        Instant now = Instant.now();
        Invitation invitation = invitations.findByTokenHashForUpdate(Tokens.sha256Hex(rawToken))
                .filter(i -> i.isUsable(now))
                .orElseThrow(InvitationService::invalid);
        UserAccount user = users.getAccount(userId);
        if (!user.email().equalsIgnoreCase(invitation.getEmail())) {
            throw ApiException.forbidden("invitation_email_mismatch",
                    "This invitation was sent to a different email address");
        }
        if (!user.emailVerified()) {
            throw ApiException.forbidden("email_not_verified", "Verify your email address before accepting");
        }
        UUID orgId = invitation.getOrganizationId();
        if (!members.existsByOrganizationIdAndUserId(orgId, userId)) {
            members.save(new OrganizationMember(orgId, userId, invitation.getRole()));
        }
        invitation.accept(now);
        events.publishEvent(AuditEvent.ofOrganization(orgId, userId, "invitation.accepted", "invitation",
                invitation.getId(), Map.of("role", invitation.getRole().name())));
        return organizations.get(orgId, userId);
    }

    private static ApiException invalid() {
        return ApiException.notFound("invitation_invalid", "This invitation is invalid, expired or already used");
    }

    public record InvitationView(UUID id, String email, OrganizationRole role, Instant expiresAt, Instant createdAt) {
        static InvitationView of(Invitation i) {
            return new InvitationView(i.getId(), i.getEmail(), i.getRole(), i.getExpiresAt(), i.getCreatedAt());
        }
    }

    public record InvitationPreview(String organizationName, String email, OrganizationRole role, String invitedBy,
            Instant expiresAt) {
    }
}
