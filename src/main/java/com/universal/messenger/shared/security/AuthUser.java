package com.universal.messenger.shared.security;

import java.time.Instant;
import java.util.UUID;

/**
 * The authenticated platform user behind the current request, taken from the verified
 * access token. Declare it as a controller parameter to receive it.
 */
public record AuthUser(UUID id, String email, String tokenId, Instant tokenExpiresAt) {
}
