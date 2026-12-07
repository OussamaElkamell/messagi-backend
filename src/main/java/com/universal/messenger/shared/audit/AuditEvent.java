package com.universal.messenger.shared.audit;

import java.util.Map;
import java.util.UUID;

/**
 * Published by any module when something security-relevant happens. The audit module
 * listens synchronously, so the log entry commits or rolls back with the action itself.
 * Never put secrets (tokens, passwords) in {@code metadata}.
 */
public record AuditEvent(
        UUID organizationId,
        UUID actorUserId,
        String action,
        String targetType,
        UUID targetId,
        Map<String, Object> metadata) {

    public static AuditEvent ofUser(UUID actorUserId, String action) {
        return new AuditEvent(null, actorUserId, action, "user", actorUserId, Map.of());
    }

    public static AuditEvent ofOrganization(UUID organizationId, UUID actorUserId, String action,
            String targetType, UUID targetId, Map<String, Object> metadata) {
        return new AuditEvent(organizationId, actorUserId, action, targetType, targetId, metadata);
    }
}
