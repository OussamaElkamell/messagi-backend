package com.universal.messenger.organization;

import java.util.UUID;

/** A verified membership: the caller belongs to {@code organizationId} with {@code role}. */
public record Membership(UUID organizationId, UUID userId, UUID memberId, OrganizationRole role) {
}
