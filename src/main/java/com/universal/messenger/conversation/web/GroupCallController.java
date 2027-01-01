package com.universal.messenger.conversation.web;

import com.universal.messenger.conversation.internal.CallKind;
import com.universal.messenger.conversation.internal.GroupCallService;
import com.universal.messenger.conversation.internal.Views.GroupCallView;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Group call control. WebRTC signalling goes over the WebSocket ({@code /app/group-calls.signal}). */
@RestController
@Tag(name = "Group calls")
class GroupCallController {

    private final GroupCallService calls;
    private final RateLimiter rateLimiter;

    GroupCallController(GroupCallService calls, RateLimiter rateLimiter) {
        this.calls = calls;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping("/api/v1/conversations/{conversationId}/group-calls")
    @Operation(summary = "Start a call in a group (rings everyone), or join the one already going on")
    ApiResponse<GroupCallView> start(AuthUser user, @PathVariable UUID conversationId, @Valid @RequestBody StartRequest body) {
        rateLimiter.check("call-start", user.id().toString(), 10, Duration.ofMinutes(1));
        return ApiResponse.of(calls.start(user.id(), conversationId, body.kind(), body.device()));
    }

    @PostMapping("/api/v1/group-calls/{callId}/join")
    @Operation(summary = "Join from this tab: when it rings, later, or to move the call here from another device")
    ApiResponse<GroupCallView> join(AuthUser user, @PathVariable UUID callId, @Valid @RequestBody JoinRequest body) {
        rateLimiter.check("call-join", user.id().toString(), 30, Duration.ofMinutes(1));
        return ApiResponse.of(calls.join(user.id(), callId, body.device()));
    }

    @PostMapping("/api/v1/group-calls/{callId}/leave")
    @Operation(summary = "Leave, or decline while it rings. The call goes on for the others. Idempotent")
    ApiResponse<GroupCallView> leave(AuthUser user, @PathVariable UUID callId, @Valid @RequestBody(required = false) LeaveRequest body) {
        return ApiResponse.of(calls.leave(user.id(), callId, body == null ? null : body.device()));
    }

    @GetMapping("/api/v1/group-calls/live")
    @Operation(summary = "Calls going on in your groups, joined or not")
    ApiResponse<List<GroupCallView>> live(AuthUser user) {
        return ApiResponse.of(calls.live(user.id()));
    }

    record StartRequest(@NotNull CallKind kind, @NotNull @Pattern(regexp = CallController.DEVICE) String device) {
    }

    record JoinRequest(@NotNull @Pattern(regexp = CallController.DEVICE) String device) {
    }

    record LeaveRequest(@Pattern(regexp = CallController.DEVICE) String device) {
    }
}
