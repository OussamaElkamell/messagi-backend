package com.universal.messenger.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class BrevoMailTransportTest {

    private static final EmailMessage MESSAGE = new EmailMessage("ada@example.com", "Confirm your email address",
            "text", "<p>Hi</p>", "email-verification");

    private MockRestServiceServer server;
    private BrevoMailTransport transport;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        transport = new BrevoMailTransport(builder, new BrevoProperties("test-key", "https://brevo.test/", null),
                "Messagi <no-reply@messagi.test>", 1);
    }

    @Test
    void postsTheDocumentedPayloadWithTheApiKey() throws Exception {
        server.expect(requestTo("https://brevo.test/v3/smtp/email"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("api-key", "test-key"))
                .andExpect(content().json("""
                        {"sender":{"email":"no-reply@messagi.test","name":"Messagi"},
                         "to":[{"email":"ada@example.com"}],
                         "subject":"Confirm your email address",
                         "htmlContent":"<p>Hi</p>",
                         "tags":["email-verification"]}""", true))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"messageId\":\"<1@relay.brevo.test>\"}"));
        transport.send(MESSAGE);
        server.verify();
    }

    @Test
    void retriesRateLimitsAndServerErrors() throws Exception {
        server.expect(requestTo("https://brevo.test/v3/smtp/email")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(requestTo("https://brevo.test/v3/smtp/email")).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        server.expect(requestTo("https://brevo.test/v3/smtp/email"))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body("{\"messageId\":\"x\"}"));
        transport.send(MESSAGE);
        server.verify();
    }

    @Test
    void doesNotRetryARefusalAndReportsBrevosCode() {
        server.expect(times(1), requestTo("https://brevo.test/v3/smtp/email"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"invalid_parameter\",\"message\":\"sender is not valid\"}"));
        assertThatThrownBy(() -> transport.send(MESSAGE))
                .hasMessageContaining("invalid_parameter")
                .hasMessageContaining("sender is not valid")
                .hasMessageNotContaining("test-key");
        server.verify();
    }

    @Test
    void givesUpAfterThreeAttempts() {
        server.expect(times(BrevoMailTransport.MAX_ATTEMPTS), requestTo("https://brevo.test/v3/smtp/email"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        assertThatThrownBy(() -> transport.send(MESSAGE)).hasMessageContaining("HTTP 503");
        server.verify();
    }

    @Test
    void parsesTheSenderFromMailFrom() {
        assertThat(BrevoMailTransport.parseSender("no-reply@messagi.test")).containsOnlyKeys("email");
        assertThat(BrevoMailTransport.parseSender("Messagi no-reply@messagi.test"))
                .containsEntry("name", "Messagi").containsEntry("email", "no-reply@messagi.test");
        assertThatThrownBy(() -> BrevoMailTransport.parseSender("not an address")).isInstanceOf(IllegalStateException.class);
    }
}
