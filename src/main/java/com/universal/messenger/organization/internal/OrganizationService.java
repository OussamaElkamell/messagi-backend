package com.universal.messenger.organization.internal;

import com.universal.messenger.organization.Membership;
import com.universal.messenger.organization.OrganizationAccess;
import com.universal.messenger.organization.OrganizationRole;
import com.universal.messenger.shared.audit.AuditEvent;
import com.universal.messenger.shared.error.ApiException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrganizationService {

    private static final int MAX_OWNED_ORGANIZATIONS = 20;

    private final OrganizationRepository organizations;
    private final OrganizationMemberRepository members;
    private final OrganizationAccess access;
    private final ApplicationEventPublisher events;

    OrganizationService(OrganizationRepository organizations, OrganizationMemberRepository members,
            OrganizationAccess access, ApplicationEventPublisher events) {
        this.organizations = organizations;
        this.members = members;
        this.access = access;
        this.events = events;
    }

    @Transactional(readOnly = true)
    public List<OrganizationView> listForUser(UUID userId) {
        return members.findOrganizationsOfUser(userId).stream()
                .map(r -> OrganizationView.of(r.organization(), r.role()))
                .toList();
    }

    @Transactional
    public OrganizationView create(UUID userId, String name, String requestedSlug) {
        if (members.countByUserIdAndRole(userId, OrganizationRole.OWNER) >= MAX_OWNED_ORGANIZATIONS) {
            throw ApiException.forbidden("organization_limit", "You have reached the maximum number of organizations");
        }
        String slug;
        if (requestedSlug != null && !requestedSlug.isBlank()) {
            slug = requestedSlug;
            if (organizations.existsBySlug(slug)) {
                throw ApiException.conflict("slug_taken", "This URL name is already taken");
            }
        } else {
            slug = Slugs.fromName(name);
            while (organizations.existsBySlug(slug)) {
                slug = Slugs.withSuffix(Slugs.fromName(name));
            }
        }
        Organization org = organizations.save(new Organization(name, slug));
        members.save(new OrganizationMember(org.getId(), userId, OrganizationRole.OWNER));
        events.publishEvent(AuditEvent.ofOrganization(org.getId(), userId, "organization.created",
                "organization", org.getId(), Map.of("name", org.getName())));
        return OrganizationView.of(org, OrganizationRole.OWNER);
    }

    @Transactional(readOnly = true)
    public OrganizationView get(UUID orgId, UUID userId) {
        Membership m = access.requireMember(orgId, userId);
        return OrganizationView.of(load(orgId), m.role());
    }

    @Transactional
    public OrganizationView update(UUID orgId, UUID userId, String name, String slug) {
        Membership m = access.requireRole(orgId, userId, OrganizationRole.ADMIN);
        Organization org = load(orgId);
        Map<String, Object> changes = new HashMap<>();
        if (name != null && !name.strip().equals(org.getName())) {
            changes.put("name", name.strip());
            org.rename(name);
        }
        if (slug != null && !slug.equals(org.getSlug())) {
            if (organizations.existsBySlug(slug)) {
                throw ApiException.conflict("slug_taken", "This URL name is already taken");
            }
            changes.put("slug", slug);
            org.changeSlug(slug);
        }
        if (!changes.isEmpty()) {
            events.publishEvent(AuditEvent.ofOrganization(orgId, userId, "organization.updated",
                    "organization", orgId, changes));
        }
        return OrganizationView.of(org, m.role());
    }

    @Transactional
    public void delete(UUID orgId, UUID userId) {
        access.requireRole(orgId, userId, OrganizationRole.OWNER);
        load(orgId).softDelete(Instant.now());
        events.publishEvent(AuditEvent.ofOrganization(orgId, userId, "organization.deleted",
                "organization", orgId, Map.of()));
    }

    Organization load(UUID orgId) {
        return organizations.findById(orgId)
                .orElseThrow(() -> ApiException.notFound("organization_not_found", "Organization not found"));
    }

    public record OrganizationView(UUID id, String name, String slug, String plan, Instant createdAt,
            OrganizationRole myRole) {
        static OrganizationView of(Organization o, OrganizationRole role) {
            return new OrganizationView(o.getId(), o.getName(), o.getSlug(), o.getPlan(), o.getCreatedAt(), role);
        }
    }
}
