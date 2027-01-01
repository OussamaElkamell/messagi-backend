package com.universal.messenger.conversation.internal;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code app.calls.*}: how long a call rings, and the ICE servers browsers use to reach each other.
 * STUN lets a browser learn its public address; TURN relays media when no direct path exists
 * (strict NATs, corporate firewalls). TURN credentials are minted per user with the shared secret
 * of a coturn server running {@code use-auth-secret}: short-lived, nothing stored.
 * In a group call each browser sends its sound and picture to every other one, hence the limits.
 */
@Validated
@ConfigurationProperties(prefix = "app.calls")
public record CallProperties(
        @NotNull Duration ringTimeout,
        @NotNull Duration disconnectGrace,
        List<String> stunUrls,
        List<String> turnUrls,
        String turnSecret,
        @NotNull Duration turnCredentialTtl,
        @Min(2) int groupVideoLimit,
        @Min(2) int groupAudioLimit) {

    public CallProperties {
        stunUrls = clean(stunUrls);
        turnUrls = clean(turnUrls);
    }

    boolean turnEnabled() {
        return !turnUrls.isEmpty() && turnSecret != null && !turnSecret.isBlank();
    }

    private static List<String> clean(List<String> urls) {
        return urls == null ? List.of() : urls.stream().map(String::trim).filter(u -> !u.isEmpty()).toList();
    }
}
