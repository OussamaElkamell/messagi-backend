package com.universal.messenger.shared;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Typed application configuration bound from the {@code app.*} namespace.
 * Every value comes from configuration or the environment: nothing is hardcoded in code.
 */
@Validated
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        @Valid @NotNull Web web,
        @Valid @NotNull Cors cors,
        @Valid @NotNull Jwt jwt,
        @Valid @NotNull Auth auth,
        @Valid @NotNull Invitations invitations,
        @Valid @NotNull Mail mail) {

    /**
     * {@code baseUrl}: public URL of the web app, used to build links in emails.
     * {@code proxySecret}: optional, shared with the web app, which relays sign-in requests
     * and vouches for the visitor's IP address with it.
     */
    public record Web(@NotBlank String baseUrl, String proxySecret) {
    }

    /** Browser origins allowed to call the API with credentials (the dashboard app). */
    public record Cors(@NotEmpty List<String> allowedOrigins) {
    }

    public record Jwt(@NotBlank String secret, @NotBlank String issuer, @NotNull Duration accessTokenTtl) {
    }

    /**
     * {@code cookieSameSite}: Strict, since the web app relays /auth from its own origin. None is
     * only for a client on an unrelated domain calling /auth directly (requires cookieSecure, and
     * browsers that block third-party cookies refuse it).
     */
    public record Auth(
            @NotNull Duration refreshTokenTtl,
            boolean cookieSecure,
            @NotNull @Pattern(regexp = "Strict|Lax|None") String cookieSameSite,
            @NotNull Duration emailVerificationTtl,
            @NotNull Duration passwordResetTtl) {
    }

    public record Invitations(@NotNull Duration ttl) {
    }

    public record Mail(@NotBlank String from) {
    }
}
