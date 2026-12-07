package com.universal.messenger.conversation.web;

import com.universal.messenger.conversation.internal.CallKind;
import com.universal.messenger.conversation.internal.CallService;
import com.universal.messenger.conversation.internal.Views.CallView;
import com.universal.messenger.conversation.internal.Views.IceConfig;
import com.universal.messenger.shared.api.ApiResponse;
import com.universal.messenger.shared.ratelimit.RateLimiter;
import com.universal.messenger.shared.security.AuthUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Call control. WebRTC signalling itself goes over the WebSocket ({@code /app/calls.signal}). */
@RestController
@Tag(name = "Calls")
class CallController {

    /** Per-tab id chosen by the client: signalling is routed to the tab that holds the call. */
    static final String DEVICE = "^[A-Za-z0-9_-]{8,64}$";

    private final CallService calls;
    private final RateLimiter rateLimiter;

    CallController(CallService calls, RateLimiter rateLimiter) {
        this.calls = calls;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping("/api/v1/conversations/{conversationId}/calls")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Start a voice or video call in a direct conversation (rings the other person)")
    ApiResponse<CallView> start(AuthUser user, @PathVariable UUID conversationId, @Valid @RequestBody StartRequest body) {
        rateLimiter.check("call-start", user.id().toString(), 10, Duration.ofMinutes(1));
        return ApiResponse.of(calls.start(user.id(), conversationId, body.kind(), body.device()));
    }

    @PostMapping("/api/v1/calls/{callId}/accept")
    @Operation(summary = "Answer a ringing call from this tab")
    ApiResponse<CallView> accept(AuthUser user, @PathVariable UUID callId, @Valid @RequestBody DeviceRequest body) {
        return ApiResponse.of(calls.accept(user.id(), callId, body.device()));
    }

    @PostMapping("/api/v1/calls/{callId}/end")
    @Operation(summary = "Hang up, cancel (caller, while ringing) or decline (callee, while ringing). Idempotent")
    ApiResponse<CallView> end(AuthUser user, @PathVariable UUID callId, @RequestBody(required = false) EndRequest body) {
        return ApiResponse.of(calls.end(user.id(), callId, body != null && Boolean.TRUE.equals(body.failed())));
    }

    @GetMapping("/api/v1/calls/{callId}")
    @Operation(summary = "A call you are part of")
    ApiResponse<CallView> get(AuthUser user, @PathVariable UUID callId) {
        return ApiResponse.of(calls.get(user.id(), callId));
    }

    @GetMapping("/api/v1/calls/live")
    @Operation(summary = "Your ringing or ongoing calls")
    ApiResponse<List<CallView>> live(AuthUser user) {
        return ApiResponse.of(calls.live(user.id()));
    }

    @GetMapping("/api/v1/calls/ice-servers")
    @Operation(summary = "STUN/TURN servers for RTCPeerConnection, with short-lived TURN credentials")
    ApiResponse<IceConfig> iceServers(AuthUser user) {
        return ApiResponse.of(calls.iceServers(user.id()));
    }

    record StartRequest(@NotNull CallKind kind, @NotNull @Pattern(regexp = DEVICE) String device) {
    }

    record DeviceRequest(@NotNull @Pattern(regexp = DEVICE) String device) {
    }

    record EndRequest(Boolean failed) {
    }
}
