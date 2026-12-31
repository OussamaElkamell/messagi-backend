package com.universal.messenger.auth;

import com.universal.messenger.auth.internal.RefreshTokenRepository;
import java.time.Instant;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Tells other modules which sign-in sessions are still open. */
@Component
public class SessionRegistry {

    private final RefreshTokenRepository refreshTokens;

    SessionRegistry(RefreshTokenRepository refreshTokens) {
        this.refreshTokens = refreshTokens;
    }

    public Set<UUID> activeAmong(Collection<UUID> sessionIds) {
        return sessionIds.isEmpty() ? Set.of() : refreshTokens.findActiveFamilies(sessionIds, Instant.now());
    }
}
