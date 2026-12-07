package com.universal.messenger.realtime.internal;

import com.universal.messenger.organization.OrganizationAccess;
import com.universal.messenger.realtime.RealtimePublisher;
import com.universal.messenger.shared.error.ApiException;
import java.security.Principal;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;

/**
 * Authenticates and authorizes every inbound STOMP frame.
 * <ul>
 *   <li>CONNECT must carry {@code Authorization: Bearer <access token>}, validated exactly like
 *       REST calls (signature, issuer, expiry, token type, revocation).</li>
 *   <li>SUBSCRIBE is allowed only to the user's own queue and to presence topics of
 *       organizations the user belongs to. Everything else is refused.</li>
 *   <li>SEND/SUBSCRIBE after the access token expired fail, so the client reconnects with a
 *       fresh token: a revoked session cannot keep a socket alive past the token lifetime.</li>
 * </ul>
 */
@Component
class StompAuthInterceptor implements ChannelInterceptor {

    private static final Pattern ORG_PRESENCE = Pattern.compile("^/topic/org\\.([0-9a-f-]{36})\\.presence$");
    private static final String OWN_QUEUE = "/user" + RealtimePublisher.USER_QUEUE;

    private final JwtDecoder jwtDecoder;
    private final OrganizationAccess organizations;

    StompAuthInterceptor(JwtDecoder jwtDecoder, OrganizationAccess organizations) {
        this.jwtDecoder = jwtDecoder;
        this.organizations = organizations;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }
        StompCommand command = accessor.getCommand();
        switch (command) {
            case CONNECT -> accessor.setUser(authenticate(accessor.getFirstNativeHeader("Authorization")));
            case SUBSCRIBE -> authorizeSubscription(requireUser(accessor), accessor.getDestination());
            case SEND -> {
                requireUser(accessor);
                String destination = accessor.getDestination();
                if (destination == null || !destination.startsWith("/app/")) {
                    throw new MessageDeliveryException("Sending to " + destination + " is not allowed");
                }
            }
            default -> {
                // DISCONNECT, UNSUBSCRIBE, ACK...: nothing to check.
            }
        }
        return message;
    }

    private StompPrincipal authenticate(String header) {
        if (header == null || !header.startsWith("Bearer ")) {
            throw new MessageDeliveryException("Missing access token");
        }
        try {
            Jwt jwt = jwtDecoder.decode(header.substring("Bearer ".length()).trim());
            return new StompPrincipal(UUID.fromString(jwt.getSubject()), jwt.getExpiresAt());
        } catch (JwtException | IllegalArgumentException e) {
            throw new MessageDeliveryException("Invalid access token");
        }
    }

    private static StompPrincipal requireUser(StompHeaderAccessor accessor) {
        Principal user = accessor.getUser();
        if (!(user instanceof StompPrincipal principal)) {
            throw new MessageDeliveryException("Not authenticated");
        }
        if (principal.tokenExpiresAt() != null && Instant.now().isAfter(principal.tokenExpiresAt())) {
            throw new MessageDeliveryException("Access token expired");
        }
        return principal;
    }

    private void authorizeSubscription(StompPrincipal user, String destination) {
        if (OWN_QUEUE.equals(destination)) {
            return;
        }
        Matcher presence = destination == null ? null : ORG_PRESENCE.matcher(destination);
        if (presence != null && presence.matches()) {
            try {
                organizations.requireMember(UUID.fromString(presence.group(1)), user.userId());
                return;
            } catch (ApiException | IllegalArgumentException e) {
                throw new MessageDeliveryException("Subscription not allowed");
            }
        }
        throw new MessageDeliveryException("Subscription not allowed");
    }
}
