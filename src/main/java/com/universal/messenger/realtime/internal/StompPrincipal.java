package com.universal.messenger.realtime.internal;

import java.security.Principal;
import java.time.Instant;
import java.util.UUID;

/** The authenticated user of a STOMP session; its name is the user id (used for /user destinations). */
record StompPrincipal(UUID userId, Instant tokenExpiresAt) implements Principal {

    @Override
    public String getName() {
        return userId.toString();
    }
}
