package com.universal.messenger.auth.internal;

import com.universal.messenger.notification.EmailService;
import com.universal.messenger.shared.AppProperties;
import com.universal.messenger.shared.audit.AuditEvent;
import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.shared.ratelimit.RateLimiter;
import com.universal.messenger.shared.security.AuthUser;
import com.universal.messenger.shared.security.Tokens;
import com.universal.messenger.shared.web.ClientInfo;
import com.universal.messenger.user.UserAccount;
import com.universal.messenger.user.UserService;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Authentication use cases. Sessions are rotating refresh-token families:
 * <ol>
 *   <li>each refresh burns the presented token and issues a successor in the same family;</li>
 *   <li>presenting an already-rotated token (outside a short race window) means it was stolen
 *       or replayed, so the whole family is revoked;</li>
 *   <li>access tokens are short-lived and additionally revocable through {@link RevocationStore}.</li>
 * </ol>
 */
@Service
public class AuthService {

    /** Two tabs refreshing at the same moment present the same token; tolerate that briefly. */
    private static final Duration ROTATION_RACE_WINDOW = Duration.ofSeconds(10);

    private final UserService users;
    private final RefreshTokenRepository refreshTokens;
    private final UserTokenService userTokens;
    private final JwtService jwt;
    private final RevocationStore revocations;
    private final EmailService email;
    private final RateLimiter rateLimiter;
    private final ApplicationEventPublisher events;
    private final AppProperties props;

    AuthService(UserService users, RefreshTokenRepository refreshTokens, UserTokenService userTokens, JwtService jwt,
            RevocationStore revocations, EmailService email, RateLimiter rateLimiter,
            ApplicationEventPublisher events, AppProperties props) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.userTokens = userTokens;
        this.jwt = jwt;
        this.revocations = revocations;
        this.email = email;
        this.rateLimiter = rateLimiter;
        this.events = events;
        this.props = props;
    }

    @Transactional
    public AuthResult register(String emailAddress, String password, String displayName, ClientInfo client) {
        rateLimiter.check("register-ip", client.ipAddress(), 10, Duration.ofHours(1));
        UserAccount user = users.register(emailAddress, password, displayName);
        sendVerification(user);
        events.publishEvent(AuditEvent.ofUser(user.id(), "user.registered"));
        return startSession(user, client);
    }

    @Transactional
    public AuthResult login(String emailAddress, String password, ClientInfo client) {
        rateLimiter.check("login-ip", client.ipAddress(), 50, Duration.ofMinutes(15));
        rateLimiter.check("login-account", client.ipAddress() + "|" + emailAddress.strip().toLowerCase(), 10,
                Duration.ofMinutes(15));
        UserAccount user = users.authenticate(emailAddress, password)
                .orElseThrow(() -> ApiException.unauthorized("invalid_credentials", "Email or password is incorrect"));
        if (!user.active()) {
            throw ApiException.forbidden("account_disabled", "This account has been disabled");
        }
        events.publishEvent(AuditEvent.ofUser(user.id(), "user.login"));
        return startSession(user, client);
    }

    /** Rotates the refresh token. Never rolls back, so a reuse-triggered revocation sticks. */
    @Transactional(noRollbackFor = ApiException.class)
    public AuthResult refresh(String rawRefreshToken, ClientInfo client) {
        rateLimiter.check("refresh-ip", client.ipAddress(), 120, Duration.ofMinutes(1));
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw invalidSession();
        }
        Instant now = Instant.now();
        RefreshToken current = refreshTokens.findByHashForUpdate(Tokens.sha256Hex(rawRefreshToken))
                .orElseThrow(AuthService::invalidSession);

        if (current.isRevoked()) {
            // Only a replayed *rotated* token signals theft. Tokens of an already-ended session
            // (logout, reuse, password change) are simply rejected.
            boolean replayedAfterRotation = RefreshToken.REASON_ROTATED.equals(current.getRevokedReason())
                    && !current.getRevokedAt().isAfter(now.minus(ROTATION_RACE_WINDOW));
            if (replayedAfterRotation) {
                refreshTokens.revokeFamily(current.getFamilyId(), RefreshToken.REASON_REUSE, now);
                events.publishEvent(new AuditEvent(null, current.getUserId(), "auth.refresh_token_reuse", "session",
                        current.getFamilyId(), Map.of()));
            }
            throw invalidSession();
        }
        if (current.isExpired(now)) {
            throw invalidSession();
        }
        UserAccount user = users.getAccount(current.getUserId());
        if (!user.active()) {
            refreshTokens.revokeFamily(current.getFamilyId(), RefreshToken.REASON_REVOKED, now);
            throw invalidSession();
        }

        String raw = Tokens.generate();
        RefreshToken next = refreshTokens.save(new RefreshToken(user.id(), current.getFamilyId(),
                Tokens.sha256Hex(raw), now.plus(props.auth().refreshTokenTtl()), current.getSessionStartedAt(),
                client.userAgent(), client.ipAddress()));
        current.markRotated(now, next.getId());
        JwtService.AccessToken access = jwt.issue(user.id(), user.email(), current.getFamilyId());
        return new AuthResult(access.value(), access.expiresAt(), user, raw, current.getFamilyId());
    }

    @Transactional
    public void logout(String rawRefreshToken, Optional<AuthUser> caller) {
        if (rawRefreshToken != null && !rawRefreshToken.isBlank()) {
            refreshTokens.findByTokenHash(Tokens.sha256Hex(rawRefreshToken))
                    .ifPresent(t -> refreshTokens.revokeFamily(t.getFamilyId(), RefreshToken.REASON_LOGOUT, Instant.now()));
        }
        caller.ifPresent(u -> revocations.denyToken(u.tokenId(), u.tokenExpiresAt()));
    }

    /**
     * Opening the link again (a reload, or a mail scanner that opened it first) succeeds once the
     * address is confirmed: that changes nothing and signs nobody in.
     */
    @Transactional
    public void verifyEmail(String rawToken) {
        boolean alreadyVerified = userTokens.lockOwner(rawToken, UserToken.Purpose.EMAIL_VERIFICATION)
                .map(users::getAccount).map(UserAccount::emailVerified).orElse(false);
        if (alreadyVerified) {
            return;
        }
        UUID userId = userTokens.consume(rawToken, UserToken.Purpose.EMAIL_VERIFICATION);
        users.markEmailVerified(userId);
        events.publishEvent(AuditEvent.ofUser(userId, "user.email_verified"));
    }

    @Transactional
    public void resendVerification(UUID userId) {
        rateLimiter.check("verify-resend", userId.toString(), 5, Duration.ofHours(1));
        UserAccount user = users.getAccount(userId);
        if (user.emailVerified()) {
            throw ApiException.conflict("already_verified", "This email address is already verified");
        }
        sendVerification(user);
    }

    /** Always succeeds from the caller's point of view, so it can't be used to probe for accounts. */
    @Transactional
    public void requestPasswordReset(String emailAddress, ClientInfo client) {
        rateLimiter.check("forgot-ip", client.ipAddress(), 20, Duration.ofHours(1));
        rateLimiter.check("forgot-account", emailAddress.strip().toLowerCase(), 5, Duration.ofHours(1));
        users.findByEmail(emailAddress).filter(UserAccount::active).ifPresent(user -> {
            String raw = userTokens.issue(user.id(), UserToken.Purpose.PASSWORD_RESET, props.auth().passwordResetTtl());
            email.sendPasswordReset(user.email(), user.displayName(), link("/reset-password", raw));
            events.publishEvent(AuditEvent.ofUser(user.id(), "user.password_reset_requested"));
        });
    }

    /** Sets a new password and signs the user out everywhere. */
    @Transactional
    public void resetPassword(String rawToken, String newPassword) {
        UUID userId = userTokens.consume(rawToken, UserToken.Purpose.PASSWORD_RESET);
        users.changePassword(userId, newPassword);
        Instant now = Instant.now();
        refreshTokens.revokeAllForUser(userId, RefreshToken.REASON_PASSWORD, now);
        revocations.revokeIssuedBefore(userId, now);
        users.markEmailVerified(userId); // the reset link proved ownership of the address
        events.publishEvent(AuditEvent.ofUser(userId, "user.password_reset"));
    }

    /** Changes the password, keeps the current session, signs out every other one. */
    @Transactional
    public AuthResult changePassword(AuthUser caller, String currentPassword, String newPassword,
            String rawRefreshToken) {
        rateLimiter.check("password-change", caller.id().toString(), 10, Duration.ofHours(1));
        if (!users.passwordMatches(caller.id(), currentPassword)) {
            throw ApiException.badRequest("invalid_current_password", "The current password is incorrect");
        }
        users.changePassword(caller.id(), newPassword);
        Instant now = Instant.now();
        UUID currentFamily = currentFamily(rawRefreshToken, caller.id());
        if (currentFamily != null) {
            refreshTokens.revokeAllForUserExcept(caller.id(), RefreshToken.REASON_PASSWORD, now, currentFamily);
        } else {
            refreshTokens.revokeAllForUser(caller.id(), RefreshToken.REASON_PASSWORD, now);
        }
        revocations.revokeIssuedBefore(caller.id(), now);
        events.publishEvent(AuditEvent.ofUser(caller.id(), "user.password_changed"));
        UserAccount user = users.getAccount(caller.id());
        JwtService.AccessToken access = jwt.issue(user.id(), user.email(), currentFamily);
        return new AuthResult(access.value(), access.expiresAt(), user, null, currentFamily);
    }

    @Transactional(readOnly = true)
    public List<SessionView> listSessions(UUID userId, String rawRefreshToken) {
        UUID currentFamily = currentFamily(rawRefreshToken, userId);
        return refreshTokens.findActiveByUser(userId, Instant.now()).stream()
                .map(t -> new SessionView(t.getFamilyId(), t.getUserAgent(), t.getIpAddress(),
                        t.getSessionStartedAt(), t.getCreatedAt(), t.getFamilyId().equals(currentFamily)))
                .toList();
    }

    @Transactional
    public void revokeSession(UUID userId, UUID sessionId) {
        if (!refreshTokens.existsByFamilyIdAndUserId(sessionId, userId)) {
            throw ApiException.notFound("session_not_found", "Session not found");
        }
        refreshTokens.revokeFamily(sessionId, RefreshToken.REASON_REVOKED, Instant.now());
        events.publishEvent(new AuditEvent(null, userId, "auth.session_revoked", "session", sessionId, Map.of()));
    }

    private AuthResult startSession(UserAccount user, ClientInfo client) {
        Instant now = Instant.now();
        String raw = Tokens.generate();
        UUID familyId = UUID.randomUUID();
        refreshTokens.save(new RefreshToken(user.id(), familyId, Tokens.sha256Hex(raw),
                now.plus(props.auth().refreshTokenTtl()), now, client.userAgent(), client.ipAddress()));
        JwtService.AccessToken access = jwt.issue(user.id(), user.email(), familyId);
        return new AuthResult(access.value(), access.expiresAt(), user, raw, familyId);
    }

    private void sendVerification(UserAccount user) {
        String raw = userTokens.issue(user.id(), UserToken.Purpose.EMAIL_VERIFICATION,
                props.auth().emailVerificationTtl());
        email.sendEmailVerification(user.email(), user.displayName(), link("/verify-email", raw));
    }

    private UUID currentFamily(String rawRefreshToken, UUID userId) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return null;
        }
        return refreshTokens.findByTokenHash(Tokens.sha256Hex(rawRefreshToken))
                .filter(t -> t.getUserId().equals(userId))
                .map(RefreshToken::getFamilyId)
                .orElse(null);
    }

    private String link(String path, String token) {
        return props.web().baseUrl() + path + "?token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    private static ApiException invalidSession() {
        return ApiException.unauthorized("invalid_session", "Your session has expired. Please sign in again.");
    }

    /** Result of a successful sign-in or refresh. {@code refreshToken} goes into the cookie only. */
    public record AuthResult(String accessToken, Instant expiresAt, UserAccount user, String refreshToken,
            UUID sessionId) {
    }

    public record SessionView(UUID id, String userAgent, String ipAddress, Instant startedAt,
            Instant lastActiveAt, boolean current) {
    }
}
