package com.universal.messenger.push.internal;

import java.util.UUID;

/** A device's address at its push service, with the keys its notifications are encrypted for. */
public record PushSubscription(UUID id, UUID userId, UUID sessionId, String endpoint, String p256dh, String auth) {
}
