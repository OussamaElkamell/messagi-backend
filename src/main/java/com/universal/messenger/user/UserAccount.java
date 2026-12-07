package com.universal.messenger.user;

import java.time.Instant;
import java.util.UUID;

/** A platform user as seen by the account owner and by other modules. */
public record UserAccount(
        UUID id,
        String email,
        String displayName,
        String avatarUrl,
        boolean emailVerified,
        boolean active,
        Instant createdAt) {
}
