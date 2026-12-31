package com.universal.messenger.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.universal.messenger.support.IntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

class AuthFlowIntegrationTest extends IntegrationTest {

    @Test
    void registerReturnsAccessTokenAndHttpOnlyStrictRefreshCookie() throws Exception {
        String email = uniqueEmail("Alice");
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("email", email.toUpperCase(), "password", PASSWORD, "displayName", "Alice"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.data.user.email").value(email.toLowerCase()))
                .andExpect(jsonPath("$.data.user.emailVerified").value(false))
                .andExpect(cookie().httpOnly("um_rt", true))
                .andExpect(cookie().path("um_rt", "/api/v1/auth"))
                .andExpect(cookie().sameSite("um_rt", "Strict"));

        // a verification token was issued (only its hash is stored)
        Integer tokens = jdbc.queryForObject("""
                select count(*) from user_tokens t join users u on u.id = t.user_id
                where u.email = ? and t.purpose = 'EMAIL_VERIFICATION' and t.used_at is null""", Integer.class, email.toLowerCase());
        assertThat(tokens).isEqualTo(1);
    }

    @Test
    void visitorAddressFromTheWebAppIsBelievedOnlyWithTheSharedSecret() throws Exception {
        assertThat(sessionIpAfterRegistering("test-proxy-secret")).isEqualTo("198.51.100.7");
        assertThat(sessionIpAfterRegistering("wrong-secret")).isEqualTo("127.0.0.1");
    }

    private String sessionIpAfterRegistering(String secret) throws Exception {
        String email = uniqueEmail("proxied");
        MvcResult res = mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Web-Proxy-Secret", secret).header("X-Web-Client-IP", "198.51.100.7")
                        .content(toJson(Map.of("email", email, "password", PASSWORD, "displayName", "P"))))
                .andExpect(status().isCreated()).andReturn();
        String token = body(res).get("data").get("accessToken").asString();
        MvcResult sessions = mvc.perform(get("/api/v1/auth/sessions").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        return body(sessions).get("data").get(0).get("ipAddress").asString();
    }

    @Test
    void duplicateEmailIsRejectedWithStableCode() throws Exception {
        Session s = register("Bob");
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("email", s.email(), "password", PASSWORD, "displayName", "Other"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("email_taken"));
    }

    @Test
    void validationErrorsListTheFields() throws Exception {
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("email", "not-an-email", "password", "short", "displayName", ""))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors.length()").value(3));
    }

    @Test
    void loginWithWrongPasswordFailsWithoutRevealingWhy() throws Exception {
        Session s = register("Carol");
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("email", s.email(), "password", "wrong-password-123"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_credentials"));
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("email", "nobody-" + s.email(), "password", PASSWORD))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_credentials"));
    }

    @Test
    void protectedEndpointsRequireAValidToken() throws Exception {
        mvc.perform(get("/api/v1/users/me")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("unauthorized"));
        mvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer not.a.jwt"))
                .andExpect(status().isUnauthorized());
        Session s = register("Dave");
        mvc.perform(get("/api/v1/users/me").header("Authorization", s.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.displayName").value("Dave"));
    }

    @Test
    void refreshRotatesTokenAndReuseRevokesTheWholeSession() throws Exception {
        Session s = register("Erin");

        MvcResult first = mvc.perform(post("/api/v1/auth/refresh").cookie(s.cookie()).header("Origin", ORIGIN))
                .andExpect(status().isOk()).andReturn();
        String rotated = first.getResponse().getCookie("um_rt").getValue();
        assertThat(rotated).isNotEqualTo(s.refreshToken());

        // Simulate an attacker replaying the old token well after rotation (outside the race window).
        jdbc.update("update refresh_tokens set revoked_at = revoked_at - interval '1 minute' where revoked_reason = 'ROTATED' and user_id = ?",
                s.userId());
        mvc.perform(post("/api/v1/auth/refresh").cookie(s.cookie()).header("Origin", ORIGIN))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_session"));

        // The legitimate holder of the newest token is signed out too: the family is burned.
        mvc.perform(post("/api/v1/auth/refresh").cookie(new jakarta.servlet.http.Cookie("um_rt", rotated))
                        .header("Origin", ORIGIN))
                .andExpect(status().isUnauthorized());
        Integer reuseAudits = jdbc.queryForObject(
                "select count(*) from audit_logs where actor_user_id = ? and action = 'auth.refresh_token_reuse'",
                Integer.class, s.userId());
        assertThat(reuseAudits).isEqualTo(1);
    }

    @Test
    void refreshRejectsForeignOrigins() throws Exception {
        Session s = register("Frank");
        // A cross-site origin is already stopped by the CORS filter.
        mvc.perform(post("/api/v1/auth/refresh").cookie(s.cookie()).header("Origin", "https://evil.example"))
                .andExpect(status().isForbidden());
        // Without Origin/Referer, CORS does not apply and OriginGuard rejects the request.
        mvc.perform(post("/api/v1/auth/refresh").cookie(s.cookie()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("origin_not_allowed"));
        // A non-browser client claiming a lookalike origin via Referer is rejected too.
        mvc.perform(post("/api/v1/auth/refresh").cookie(s.cookie()).header("Referer", "http://localhost:3000.evil.example/x"))
                .andExpect(status().isForbidden());
    }

    @Test
    void logoutEndsSessionAndRevokesTheAccessTokenImmediately() throws Exception {
        Session s = register("Grace");
        mvc.perform(post("/api/v1/auth/logout").cookie(s.cookie()).header("Origin", ORIGIN)
                        .header("Authorization", s.bearer()))
                .andExpect(status().isNoContent())
                .andExpect(cookie().maxAge("um_rt", 0));
        mvc.perform(get("/api/v1/users/me").header("Authorization", s.bearer()))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/refresh").cookie(s.cookie()).header("Origin", ORIGIN))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void openingTheVerificationLinkAgainStillReportsSuccess() throws Exception {
        Session s = register("Heidi");
        String token = issueUserToken(s.userId(), "EMAIL_VERIFICATION");
        openVerificationLink(token).andExpect(status().isOk());
        mvc.perform(get("/api/v1/users/me").header("Authorization", s.bearer()))
                .andExpect(jsonPath("$.data.emailVerified").value(true));
        openVerificationLink(token).andExpect(status().isOk());
    }

    @Test
    void onlyTheLatestUnexpiredVerificationLinkConfirmsAnAddress() throws Exception {
        Session s = register("Heidi");
        String replaced = issueUserToken(s.userId(), "EMAIL_VERIFICATION");
        String latest = issueUserToken(s.userId(), "EMAIL_VERIFICATION");
        jdbc.update("update user_tokens set expires_at = now() - interval '1 minute' where token_hash = ?",
                com.universal.messenger.shared.security.Tokens.sha256Hex(latest));
        for (String token : java.util.List.of(replaced, latest, "unknown")) {
            openVerificationLink(token).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_token"));
        }
        mvc.perform(get("/api/v1/users/me").header("Authorization", s.bearer()))
                .andExpect(jsonPath("$.data.emailVerified").value(false));
    }

    private org.springframework.test.web.servlet.ResultActions openVerificationLink(String token) throws Exception {
        return mvc.perform(post("/api/v1/auth/verify-email").contentType(MediaType.APPLICATION_JSON)
                .content(toJson(Map.of("token", token))));
    }

    @Test
    void passwordResetChangesPasswordAndSignsOutEverywhere() throws Exception {
        Session s = register("Ivan");
        mvc.perform(post("/api/v1/auth/password/forgot").contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("email", s.email()))))
                .andExpect(status().isAccepted());
        // Same answer for unknown accounts: no enumeration.
        mvc.perform(post("/api/v1/auth/password/forgot").contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("email", "ghost-" + s.email()))))
                .andExpect(status().isAccepted());

        String token = issueUserToken(s.userId(), "PASSWORD_RESET");
        mvc.perform(post("/api/v1/auth/password/reset").contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("token", token, "newPassword", "a-brand-new-password"))))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/users/me").header("Authorization", s.bearer())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/refresh").cookie(s.cookie()).header("Origin", ORIGIN))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("email", s.email(), "password", "a-brand-new-password"))))
                .andExpect(status().isOk());
    }

    @Test
    void changingPasswordKeepsThisSessionAndCutsOffOldAccessTokens() throws Exception {
        Session s = register("Kim");
        MvcResult changed = mvc.perform(post("/api/v1/auth/password/change").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", s.bearer()).cookie(s.cookie())
                        .content(toJson(Map.of("currentPassword", PASSWORD, "newPassword", "another-long-password"))))
                .andExpect(status().isOk()).andReturn();
        String fresh = body(changed).get("data").get("accessToken").asString();
        mvc.perform(get("/api/v1/users/me").header("Authorization", s.bearer())).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + fresh)).andExpect(status().isOk());
    }

    @Test
    void sessionsCanBeListedAndRevoked() throws Exception {
        Session s = register("Judy");
        MvcResult second = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("email", s.email(), "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn();
        String otherRefresh = second.getResponse().getCookie("um_rt").getValue();

        MvcResult list = mvc.perform(get("/api/v1/auth/sessions").header("Authorization", s.bearer()).cookie(s.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andReturn();
        String otherId = null;
        for (var node : body(list).get("data")) {
            if (!node.get("current").asBoolean()) {
                otherId = node.get("id").asString();
            }
        }
        assertThat(otherId).isNotNull();
        mvc.perform(delete("/api/v1/auth/sessions/" + otherId).header("Authorization", s.bearer()))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/v1/auth/refresh").cookie(new jakarta.servlet.http.Cookie("um_rt", otherRefresh))
                        .header("Origin", ORIGIN))
                .andExpect(status().isUnauthorized());
    }
}
