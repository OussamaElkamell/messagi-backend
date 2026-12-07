package com.universal.messenger.notification.internal;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/**
 * Sends through Brevo's transactional email API: {@code POST /v3/smtp/email} with the
 * {@code api-key} header. Rate limiting (429) and server errors are retried with back-off;
 * other refusals (bad sender, no credits...) are reported with Brevo's error code and are not
 * retried. The API key is never logged.
 */
public class BrevoMailTransport implements MailTransport {

    private static final Logger log = LoggerFactory.getLogger(BrevoMailTransport.class);
    static final int MAX_ATTEMPTS = 3;

    private final RestClient client;
    private final Map<String, Object> sender;
    private final long backoffMillis;

    public BrevoMailTransport(RestClient.Builder builder, BrevoProperties props, String from) {
        this(builder, props, from, 1_000);
    }

    BrevoMailTransport(RestClient.Builder builder, BrevoProperties props, String from, long backoffMillis) {
        this.client = builder.baseUrl(props.baseUrl())
                .defaultHeader("api-key", props.apiKey())
                .defaultHeader("Accept", MediaType.APPLICATION_JSON_VALUE)
                .build();
        this.sender = parseSender(from);
        this.backoffMillis = backoffMillis;
    }

    /** Also accepts "Name address@domain" (no angle brackets), a common way to write MAIL_FROM. */
    private static final java.util.regex.Pattern LOOSE = java.util.regex.Pattern.compile("^\\s*(.*?)\\s+([^\\s<>]+@[^\\s<>]+)\\s*$");

    /** "Messagi <no-reply@example.com>" → {name, email}. */
    static Map<String, Object> parseSender(String from) {
        java.util.regex.Matcher loose = from == null || from.contains("<") ? null : LOOSE.matcher(from);
        if (loose != null && loose.matches()) {
            from = loose.group(1).replace("\"", "") + " <" + loose.group(2) + ">";
        }
        try {
            InternetAddress address = new InternetAddress(from, true);
            Map<String, Object> sender = new LinkedHashMap<>();
            sender.put("email", address.getAddress());
            if (address.getPersonal() != null && !address.getPersonal().isBlank()) {
                String name = address.getPersonal().strip();
                sender.put("name", name.length() > 70 ? name.substring(0, 70) : name);
            }
            return sender;
        } catch (AddressException e) {
            throw new IllegalStateException("MAIL_FROM is not a valid address: " + from, e);
        }
    }

    @Override
    public void send(EmailMessage message) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sender", sender);
        body.put("to", List.of(Map.of("email", message.to())));
        body.put("subject", message.subject());
        body.put("htmlContent", message.htmlBody());
        if (message.tag() != null) {
            body.put("tags", List.of(message.tag()));
        }

        for (int attempt = 1; ; attempt++) {
            Outcome outcome;
            try {
                outcome = client.post().uri("/v3/smtp/email")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(body)
                        .exchange((request, response) -> {
                            JsonNode json = null;
                            try {
                                json = response.bodyTo(JsonNode.class);
                            } catch (RuntimeException unreadable) {
                                // empty or non-JSON body: the status code says enough
                            }
                            return new Outcome(response.getStatusCode(), json);
                        });
            } catch (RestClientException e) {
                // Network failure or timeout: retry, the request most likely never reached Brevo.
                if (attempt >= MAX_ATTEMPTS) {
                    throw new MailDeliveryException("Brevo unreachable: " + e.getMessage(), e);
                }
                pause(attempt);
                continue;
            }
            HttpStatusCode status = outcome.status();
            if (status.is2xxSuccessful()) {
                log.info("Email '{}' accepted by Brevo ({})", message.subject(), text(outcome.body(), "messageId"));
                return;
            }
            boolean retryable = status.value() == 429 || status.is5xxServerError();
            String detail = "HTTP " + status.value() + " " + text(outcome.body(), "code") + ": " + text(outcome.body(), "message");
            if (!retryable || attempt >= MAX_ATTEMPTS) {
                throw new MailDeliveryException("Brevo refused the email: " + detail, null);
            }
            log.warn("Brevo attempt {} failed ({}), retrying", attempt, detail);
            pause(attempt);
        }
    }

    private void pause(int attempt) throws InterruptedException {
        Thread.sleep(backoffMillis * (1L << (attempt - 1)));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? "-" : value.asString();
    }

    private record Outcome(HttpStatusCode status, JsonNode body) {
    }

    /** Email could not be handed to the provider. */
    public static class MailDeliveryException extends Exception {
        MailDeliveryException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
