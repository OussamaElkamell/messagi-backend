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

    /** Public URL of the web app, used to build links in emails. */
    public record Web(@NotBlank String baseUrl) {
    }

    /** Browser origins allowed to call the API with credentials (the dashboard app). */
    public record Cors(@NotEmpty List<String> allowedOrigins) {
    }

    public record Jwt(@NotBlank String secret, @NotBlank String issuer, @NotNull Duration accessTokenTtl) {
    }

    /**
     * {@code cookieSameSite}: Strict when the web app and the API share a site (app.example.com +
     * api.example.com, or one origin). None only if they are on unrelated domains (requires
     * cookieSecure, and browsers that block third-party cookies will then refuse it).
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
