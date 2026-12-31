package com.universal.messenger.auth.internal;

import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.shared.security.Tokens;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class UserTokenService {

    private final UserTokenRepository tokens;

    UserTokenService(UserTokenRepository tokens) {
        this.tokens = tokens;
    }

    /** Issues a fresh token and returns the raw value (to be emailed, never stored). */
    @Transactional(propagation = Propagation.MANDATORY)
    String issue(UUID userId, UserToken.Purpose purpose, Duration ttl) {
        Instant now = Instant.now();
        tokens.invalidateOpen(userId, purpose, now);
        String raw = Tokens.generate();
        tokens.save(new UserToken(userId, purpose, Tokens.sha256Hex(raw), now.plus(ttl)));
        return raw;
    }

    /** Whose token this is, used and expired ones included. Locks it, so concurrent uses queue up. */
    @Transactional(propagation = Propagation.MANDATORY)
    Optional<UUID> lockOwner(String raw, UserToken.Purpose purpose) {
        return tokens.findForUpdate(Tokens.sha256Hex(raw), purpose).map(UserToken::getUserId);
    }

    /** Validates and burns a token, returning the user it belongs to. */
    @Transactional(propagation = Propagation.MANDATORY)
    UUID consume(String raw, UserToken.Purpose purpose) {
        Instant now = Instant.now();
        UserToken token = tokens.findForUpdate(Tokens.sha256Hex(raw), purpose)
                .filter(t -> t.isUsable(now))
                .orElseThrow(() -> ApiException.badRequest("invalid_token", "This link is invalid or has expired"));
        token.markUsed(now);
        return token.getUserId();
    }
}
