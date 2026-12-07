package com.universal.messenger.organization;

import java.util.UUID;

/**
 * Published (synchronously, inside the removing transaction) when a user stops being a member
 * of an organization, whether removed or leaving. Other modules drop the user's access to
 * organization-scoped resources in response.
 */
public record OrganizationMemberRemoved(UUID organizationId, UUID userId, UUID actorUserId) {
}
