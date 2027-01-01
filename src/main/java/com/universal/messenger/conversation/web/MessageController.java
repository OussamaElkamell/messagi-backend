package com.universal.messenger.conversation.web;

import com.universal.messenger.conversation.internal.MessageService;
import com.universal.messenger.conversation.internal.MessageService.ForwardTarget;
import com.universal.messenger.conversation.internal.MessageService.Page;
import com.universal.messenger.conversation.internal.MessageService.SendCommand;
import com.universal.messenger.conversation.internal.MessageService.SendResult;
import com.universal.messenger.conversation.internal.Views.MessageView;
import com.universal.messenger.shared.api.ApiResponse;
import com.universal.messenger.shared.security.AuthUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/conversations/{conversationId}/messages")
@Tag(name = "Messages")
class MessageController {

    private static final String CLIENT_ID = "^[A-Za-z0-9_-]{8,64}$";
    private static final String CLIENT_ID_HELP = "must be 8-64 letters, digits, '-' or '_'";

    private final MessageService messages;

    MessageController(MessageService messages) {
        this.messages = messages;
    }

    @GetMapping
    @Operation(summary = "Message history, oldest to newest. Use before (scroll back) or after (catch up) with a seq")
    ApiResponse<List<MessageView>> history(AuthUser user, @PathVariable UUID conversationId,
            @RequestParam(required = false) Long before, @RequestParam(required = false) Long after,
            @RequestParam(defaultValue = "50") int limit) {
        Page page = messages.history(user.id(), conversationId, before, after, limit);
        return ApiResponse.of(page.messages(), Map.of("hasMore", page.hasMore()));
    }

    @PostMapping
    @Operation(summary = "Send a message. Idempotent on clientMessageId: retries return the stored message (200)")
    ResponseEntity<ApiResponse<MessageView>> send(AuthUser user, @PathVariable UUID conversationId,
            @Valid @RequestBody SendRequest body) {
        SendResult result = messages.send(user.id(), conversationId,
                new SendCommand(body.clientMessageId(), body.body(), body.replyToId(), body.attachmentIds()));
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(ApiResponse.of(result.message()));
    }

    @PatchMapping("/{messageId}")
    @Operation(summary = "Edit your own message")
    ApiResponse<MessageView> edit(AuthUser user, @PathVariable UUID conversationId, @PathVariable UUID messageId,
            @Valid @RequestBody EditRequest body) {
        return ApiResponse.of(messages.edit(user.id(), conversationId, messageId, body.body()));
    }

    @DeleteMapping("/{messageId}")
    @Operation(summary = "Delete your own message for everyone")
    ApiResponse<MessageView> delete(AuthUser user, @PathVariable UUID conversationId, @PathVariable UUID messageId) {
        return ApiResponse.of(messages.delete(user.id(), conversationId, messageId));
    }

    @PostMapping("/{messageId}/forward")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Send a copy of a message to other conversations of the same organization, all or none")
    ApiResponse<List<MessageView>> forward(AuthUser user, @PathVariable UUID conversationId, @PathVariable UUID messageId,
            @Valid @RequestBody ForwardRequest body) {
        return ApiResponse.of(messages.forward(user.id(), conversationId, messageId, body.targets().stream()
                .map(t -> new ForwardTarget(t.conversationId(), t.clientMessageId())).toList()));
    }

    @PutMapping("/{messageId}/reaction")
    @Operation(summary = "React to a message with an emoji, replacing your earlier reaction")
    ApiResponse<MessageView> react(AuthUser user, @PathVariable UUID conversationId, @PathVariable UUID messageId,
            @Valid @RequestBody ReactRequest body) {
        return ApiResponse.of(messages.react(user.id(), conversationId, messageId, body.emoji()));
    }

    @DeleteMapping("/{messageId}/reaction")
    @Operation(summary = "Take your reaction back")
    ApiResponse<MessageView> unreact(AuthUser user, @PathVariable UUID conversationId, @PathVariable UUID messageId) {
        return ApiResponse.of(messages.react(user.id(), conversationId, messageId, null));
    }

    @GetMapping("/pinned")
    @Operation(summary = "Pinned messages, most recently pinned first")
    ApiResponse<List<MessageView>> pins(AuthUser user, @PathVariable UUID conversationId) {
        return ApiResponse.of(messages.pins(user.id(), conversationId));
    }

    @PutMapping("/{messageId}/pin")
    @Operation(summary = "Pin a message for everyone in the conversation")
    ApiResponse<MessageView> pin(AuthUser user, @PathVariable UUID conversationId, @PathVariable UUID messageId) {
        return ApiResponse.of(messages.pin(user.id(), conversationId, messageId, true));
    }

    @DeleteMapping("/{messageId}/pin")
    @Operation(summary = "Unpin a message")
    ApiResponse<MessageView> unpin(AuthUser user, @PathVariable UUID conversationId, @PathVariable UUID messageId) {
        return ApiResponse.of(messages.pin(user.id(), conversationId, messageId, false));
    }

    record ReactRequest(@NotBlank @Size(max = 32) String emoji) {
    }

    record ForwardRequest(@NotNull @Size(min = 1, max = 10) List<@NotNull @Valid Target> targets) {
    }

    record Target(@NotNull UUID conversationId, @NotNull @Pattern(regexp = CLIENT_ID, message = CLIENT_ID_HELP) String clientMessageId) {
    }

    record SendRequest(
            @Pattern(regexp = CLIENT_ID, message = CLIENT_ID_HELP) String clientMessageId,
            @Size(max = 4000) String body,
            UUID replyToId,
            @Size(max = 10) List<UUID> attachmentIds) {
    }

    record EditRequest(@Size(max = 4000) String body) {
    }
}
