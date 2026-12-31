package com.universal.messenger.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.universal.messenger.shared.security.Tokens;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import java.util.function.Consumer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Full-stack tests: real HTTP layer, security, PostgreSQL (messagi_test) and Redis (db 1).
 * The schema is rebuilt from the Flyway migrations once per test run.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(IntegrationTest.CleanMigrate.class)
public abstract class IntegrationTest {

    protected static final String ORIGIN = "http://localhost:3000";
    protected static final String PASSWORD = "correct-horse-battery";

    @Autowired
    protected MockMvc mvc;
    @Autowired
    protected JsonMapper json;
    @Autowired
    protected JdbcTemplate jdbc;
    @Autowired
    protected StringRedisTemplate redis;

    @BeforeEach
    void resetRateLimits() {
        var keys = redis.keys("rl:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    protected String uniqueEmail(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
    }

    /** Registers a user and returns the session (access token + refresh cookie). */
    protected Session register(String email, String name) throws Exception {
        MvcResult res = mvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new java.util.HashMap<>(java.util.Map.of(
                                "email", email, "password", PASSWORD, "displayName", name)))))
                .andExpect(status().isCreated())
                .andReturn();
        return Session.from(res, json);
    }

    protected Session register(String name) throws Exception {
        return register(uniqueEmail(name.toLowerCase()), name);
    }

    /** Marks the user's email verified directly, standing in for clicking the email link. */
    protected void verifyEmailOf(Session s) {
        jdbc.update("update users set email_verified_at = now() where id = ?", s.userId());
    }

    /** Creates an email token in the DB and returns its raw value, as the email would carry it. */
    protected String issueUserToken(UUID userId, String purpose) {
        String raw = Tokens.generate();
        jdbc.update("update user_tokens set used_at = now() where user_id = ? and purpose = ? and used_at is null",
                userId, purpose);
        jdbc.update("""
                insert into user_tokens (id, user_id, purpose, token_hash, expires_at, created_at, updated_at, version)
                values (?, ?, ?, ?, now() + interval '1 hour', now(), now(), 0)""",
                UUID.randomUUID(), userId, purpose, Tokens.sha256Hex(raw));
        return raw;
    }

    protected JsonNode body(MvcResult res) throws Exception {
        return json.readTree(res.getResponse().getContentAsString());
    }

    protected String toJson(Object o) {
        return json.writeValueAsString(o);
    }

    protected static Consumer<MockHttpServletRequestBuilder> nothing() {
        return b -> { };
    }

    public record Session(String accessToken, String refreshToken, UUID userId, String email) {

        public static Session from(MvcResult res, JsonMapper json) throws Exception {
            JsonNode data = json.readTree(res.getResponse().getContentAsString()).get("data");
            Cookie cookie = res.getResponse().getCookie("um_rt");
            return new Session(data.get("accessToken").asString(), cookie == null ? null : cookie.getValue(),
                    UUID.fromString(data.get("user").get("id").asString()), data.get("user").get("email").asString());
        }

        public String bearer() {
            return "Bearer " + accessToken;
        }

        public Cookie cookie() {
            return new Cookie("um_rt", refreshToken);
        }
    }

    @TestConfiguration
    static class CleanMigrate {
        @Bean
        FlywayMigrationStrategy cleanMigrate() {
            return (Flyway flyway) -> {
                flyway.clean();
                flyway.migrate();
            };
        }
    }
}
