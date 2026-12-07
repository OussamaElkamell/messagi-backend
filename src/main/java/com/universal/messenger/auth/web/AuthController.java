package com.universal.messenger.auth.web;

import com.universal.messenger.auth.internal.AuthService;
import com.universal.messenger.auth.internal.AuthService.AuthResult;
import com.universal.messenger.auth.internal.AuthService.SessionView;
import com.universal.messenger.auth.internal.OriginGuard;
import com.universal.messenger.shared.AppProperties;
import com.universal.messenger.shared.api.ApiResponse;
import com.universal.messenger.shared.security.AuthUser;
import com.universal.messenger.shared.web.ClientInfo;
import com.universal.messenger.user.UserAccount;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Access tokens are returned in the body and kept in memory by the client. The refresh token
 * travels only in an HttpOnly, SameSite=Strict cookie scoped to {@code /api/v1/auth}.
 */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication")
class AuthController {

    static final String REFRESH_COOKIE = "um_rt";
    private static final String COOKIE_PATH = "/api/v1/auth";

    private final AuthService auth;
    private final OriginGuard originGuard;
    private final AppProperties props;

    AuthController(AuthService auth, OriginGuard originGuard, AppProperties props) {
        this.auth = auth;
        this.originGuard = originGuard;
        this.props = props;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create an account and sign in. Sends a verification email.")
    ApiResponse<TokenResponse> register(@Valid @RequestBody RegisterRequest body, HttpServletRequest request,
            HttpServletResponse response) {
        AuthResult result = auth.register(body.email(), body.password(), body.displayName(), ClientInfo.from(request));
        return session(result, response);
    }

    @PostMapping("/login")
    @Operation(summary = "Sign in with email and password")
    ApiResponse<TokenResponse> login(@Valid @RequestBody LoginRequest body, HttpServletRequest request,
            HttpServletResponse response) {
        return session(auth.login(body.email(), body.password(), ClientInfo.from(request)), response);
    }

    @PostMapping("/refresh")
    @Operation(summary = "Exchange the refresh cookie for a new access token (rotates the cookie)")
    ApiResponse<TokenResponse> refresh(@CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken,
            HttpServletRequest request, HttpServletResponse response) {
        originGuard.require(request);
        try {
            return session(auth.refresh(refreshToken, ClientInfo.from(request)), response);
        } catch (RuntimeException e) {
            clearCookie(response);
            throw e;
        }
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "End the current session")
    void logout(@CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken,
            Optional<AuthUser> caller, HttpServletRequest request, HttpServletResponse response) {
        originGuard.require(request);
        auth.logout(refreshToken, caller);
        clearCookie(response);
    }

    @PostMapping("/verify-email")
    @Operation(summary = "Confirm an email address with the token from the verification email")
    ApiResponse<StatusResponse> verifyEmail(@Valid @RequestBody TokenRequest body) {
        auth.verifyEmail(body.token());
        return ApiResponse.of(new StatusResponse("verified"));
    }

    @PostMapping("/verify-email/resend")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Send a new verification email to the current user")
    ApiResponse<StatusResponse> resendVerification(AuthUser user) {
        auth.resendVerification(user.id());
        return ApiResponse.of(new StatusResponse("sent"));
    }

    @PostMapping("/password/forgot")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Email a password reset link (responds the same whether or not the account exists)")
    ApiResponse<StatusResponse> forgotPassword(@Valid @RequestBody ForgotPasswordRequest body,
            HttpServletRequest request) {
        auth.requestPasswordReset(body.email(), ClientInfo.from(request));
        return ApiResponse.of(new StatusResponse("sent"));
    }

    @PostMapping("/password/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Set a new password with a reset token; signs out all sessions")
    void resetPassword(@Valid @RequestBody ResetPasswordRequest body) {
        auth.resetPassword(body.token(), body.newPassword());
    }

    @PostMapping("/password/change")
    @Operation(summary = "Change password; other sessions are signed out, this one gets a fresh access token")
    ApiResponse<TokenResponse> changePassword(AuthUser user, @Valid @RequestBody ChangePasswordRequest body,
            @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken) {
        AuthResult result = auth.changePassword(user, body.currentPassword(), body.newPassword(), refreshToken);
        return ApiResponse.of(TokenResponse.from(result));
    }

    @GetMapping("/sessions")
    @Operation(summary = "Active sessions (signed-in devices) of the current user")
    ApiResponse<List<SessionView>> sessions(AuthUser user,
            @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken) {
        return ApiResponse.of(auth.listSessions(user.id(), refreshToken));
    }

    @DeleteMapping("/sessions/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Sign out one session")
    void revokeSession(AuthUser user, @PathVariable UUID sessionId) {
        auth.revokeSession(user.id(), sessionId);
    }

    private ApiResponse<TokenResponse> session(AuthResult result, HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(result.refreshToken(), props.auth().refreshTokenTtl()).toString());
        response.addHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        return ApiResponse.of(TokenResponse.from(result));
    }

    private void clearCookie(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString());
    }

    private ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(REFRESH_COOKIE, value)
                .httpOnly(true)
                .secure(props.auth().cookieSecure())
                .sameSite(props.auth().cookieSameSite())
                .path(COOKIE_PATH)
                .maxAge(maxAge)
                .build();
    }

    record RegisterRequest(
            @NotBlank @Email @Size(max = 320) String email,
            @NotBlank @Size(min = 10, max = 128, message = "must be between 10 and 128 characters") String password,
            @NotBlank @Size(max = 80) String displayName) {
    }

    record LoginRequest(@NotBlank @Size(max = 320) String email, @NotBlank @Size(max = 128) String password) {
    }

    record TokenRequest(@NotBlank @Size(max = 128) String token) {
    }

    record ForgotPasswordRequest(@NotBlank @Email @Size(max = 320) String email) {
    }

    record ResetPasswordRequest(
            @NotBlank @Size(max = 128) String token,
            @NotBlank @Size(min = 10, max = 128, message = "must be between 10 and 128 characters") String newPassword) {
    }

    record ChangePasswordRequest(
            @NotBlank @Size(max = 128) String currentPassword,
            @NotBlank @Size(min = 10, max = 128, message = "must be between 10 and 128 characters") String newPassword) {
    }

    record StatusResponse(String status) {
    }

    record TokenResponse(String accessToken, String tokenType, Instant expiresAt, UserAccount user) {
        static TokenResponse from(AuthResult r) {
            return new TokenResponse(r.accessToken(), "Bearer", r.expiresAt(), r.user());
        }
    }
}
