package com.universal.messenger.notification.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Brevo transactional email (https://developers.brevo.com/reference/sendtransacemail).
 * Mail goes through Brevo whenever {@code apiKey} (env BREVO_API_KEY) is set.
 */
@ConfigurationProperties("app.mail.brevo")
public record BrevoProperties(String apiKey, String baseUrl, Duration timeout) {

    public BrevoProperties {
        baseUrl = baseUrl == null || baseUrl.isBlank() ? "https://api.brevo.com" : baseUrl.replaceAll("/+$", "");
        timeout = timeout == null ? Duration.ofSeconds(15) : timeout;
    }

    public boolean enabled() {
        return apiKey != null && !apiKey.isBlank();
    }
}
