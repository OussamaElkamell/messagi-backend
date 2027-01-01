package com.universal.messenger.push.web;

import com.universal.messenger.push.PushMessage;
import com.universal.messenger.push.PushPreferences;
import com.universal.messenger.push.PushService;
import com.universal.messenger.push.internal.PushPreferencesStore;
import com.universal.messenger.push.internal.PushEndpoints;
import com.universal.messenger.push.internal.PushSubscriptionStore;
import com.universal.messenger.push.internal.VapidKeys;
import com.universal.messenger.shared.api.ApiResponse;
import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.shared.ratelimit.RateLimiter;
import com.universal.messenger.shared.security.AuthUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/push")
@Tag(name = "Push notifications")
class PushController {

    private final VapidKeys keys;
    private final PushSubscriptionStore subscriptions;
    private final PushPreferencesStore preferences;
    private final PushService push;
    private final RateLimiter rateLimiter;

    PushController(VapidKeys keys, PushSubscriptionStore subscriptions, PushPreferencesStore preferences,
            PushService push, RateLimiter rateLimiter) {
        this.keys = keys;
        this.subscriptions = subscriptions;
        this.preferences = preferences;
        this.push = push;
        this.rateLimiter = rateLimiter;
    }

    @GetMapping("/public-key")
    @Operation(summary = "Key the browser needs to subscribe to this server's notifications")
    ApiResponse<PublicKey> publicKey(AuthUser user) {
        return ApiResponse.of(new PublicKey(keys.publicKey()));
    }

    @PostMapping("/subscriptions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Send this user's notifications to this device, until it signs out")
    void subscribe(AuthUser user, @Valid @RequestBody SubscribeRequest body) {
        rateLimiter.check("push-subscribe", user.id().toString(), 30, Duration.ofMinutes(10));
        if (!PushEndpoints.isValid(body.endpoint(), body.keys().p256dh(), body.keys().auth())) {
            throw ApiException.badRequest("invalid_subscription", "This browser's push service isn't supported");
        }
        subscriptions.save(user.id(), session(user), body.endpoint(), body.keys().p256dh(), body.keys().auth());
    }

    /** POST, not DELETE: the endpoint is a secret address and must not end up in a URL or a log. */
    @PostMapping("/subscriptions/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Stop notifications on one device")
    void unsubscribe(AuthUser user, @Valid @RequestBody UnsubscribeRequest body) {
        subscriptions.deleteOwn(user.id(), body.endpoint());
    }

    @GetMapping("/preferences")
    @Operation(summary = "What the caller wants to be notified about, on all their devices")
    ApiResponse<PushPreferences> preferences(AuthUser user) {
        return ApiResponse.of(preferences.find(List.of(user.id())).get(user.id()));
    }

    @PutMapping("/preferences")
    @Operation(summary = "Change what the caller is notified about")
    ApiResponse<PushPreferences> savePreferences(AuthUser user, @Valid @RequestBody PreferencesRequest body) {
        PushPreferences chosen = new PushPreferences(body.directMessages(), body.groupMessages(), body.calls(), body.showPreview());
        preferences.save(user.id(), chosen);
        return ApiResponse.of(chosen);
    }

    @PostMapping("/test")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Send a test notification to this device")
    void test(AuthUser user) {
        rateLimiter.check("push-test", user.id().toString(), 5, Duration.ofMinutes(5));
        push.sendToSession(user.id(), session(user), new PushMessage("test", "Notifications are on",
                "Messages and calls will reach this device.", "/app", "test", Duration.ofMinutes(1), true, null));
    }

    private static UUID session(AuthUser user) {
        if (user.sessionId() == null) {
            throw ApiException.conflict("session_unknown", "Reload the page and try again");
        }
        return user.sessionId();
    }

    record PreferencesRequest(@NotNull Boolean directMessages, @NotNull Boolean groupMessages, @NotNull Boolean calls,
            @NotNull Boolean showPreview) {
    }

    record PublicKey(String publicKey) {
    }

    record SubscribeRequest(@NotBlank @Size(max = 1024) String endpoint, @NotNull @Valid Keys keys) {
    }

    record Keys(@NotBlank @Size(max = 100) String p256dh, @NotBlank @Size(max = 32) String auth) {
    }

    record UnsubscribeRequest(@NotBlank @Size(max = 1024) String endpoint) {
    }
}
