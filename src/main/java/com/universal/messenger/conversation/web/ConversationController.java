package com.universal.messenger.conversation.web;

import com.universal.messenger.conversation.internal.ConversationService;
import com.universal.messenger.conversation.internal.ConversationService.Created;
import com.universal.messenger.conversation.internal.ConversationService.Filter;
import com.universal.messenger.conversation.internal.ConversationService.ListPage;
import com.universal.messenger.conversation.internal.Views.ConversationView;
import com.universal.messenger.conversation.internal.Views.Receipt;
import com.universal.messenger.shared.api.ApiResponse;
import com.universal.messenger.shared.security.AuthUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.HashMap;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Conversations")
class ConversationController {

    private final ConversationService conversations;

    ConversationController(ConversationService conversations) {
        this.conversations = conversations;
    }

    @GetMapping("/organizations/{orgId}/conversations")
    @Operation(summary = "The caller's conversations in an organization, most recent first")
    ApiResponse<List<ConversationView>> list(AuthUser user, @PathVariable UUID orgId,
            @RequestParam(defaultValue = "ALL") Filter filter, @RequestParam(required = false) String q,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "30") int limit) {
        ListPage page = conversations.list(orgId, user.id(), filter, q, cursor, limit);
        Map<String, Object> meta = new HashMap<>();
        meta.put("nextCursor", page.nextCursor());
        return ApiResponse.of(page.conversations(), meta);
    }

    @GetMapping("/organizations/{orgId}/conversations/unread-count")
    @Operation(summary = "Number of conversations with unread messages (not archived, not muted)")
    ApiResponse<Map<String, Long>> unreadCount(AuthUser user, @PathVariable UUID orgId) {
        return ApiResponse.of(Map.of("count", conversations.unreadCount(orgId, user.id())));
    }

    @PostMapping("/organizations/{orgId}/conversations")
    @Operation(summary = "Open a direct conversation (find-or-create) or create a group")
    ResponseEntity<ApiResponse<ConversationView>> create(AuthUser user, @PathVariable UUID orgId,
            @Valid @RequestBody CreateConversationRequest body) {
        Created result = body.type() == Type.DIRECT
                ? conversations.openDirect(orgId, user.id(), body.userIds().isEmpty() ? null : body.userIds().get(0))
                : conversations.createGroup(orgId, user.id(), body.title(), body.userIds());
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(ApiResponse.of(result.conversation()));
    }

    @GetMapping("/conversations/{conversationId}")
    @Operation(summary = "One conversation")
    ApiResponse<ConversationView> get(AuthUser user, @PathVariable UUID conversationId) {
        return ApiResponse.of(conversations.get(user.id(), conversationId));
    }

    @PatchMapping("/conversations/{conversationId}")
    @Operation(summary = "Rename a group")
    ApiResponse<ConversationView> rename(AuthUser user, @PathVariable UUID conversationId,
            @Valid @RequestBody RenameRequest body) {
        return ApiResponse.of(conversations.rename(user.id(), conversationId, body.title()));
    }

    @PostMapping("/conversations/{conversationId}/participants")
    @Operation(summary = "Add organization members to a group")
    ApiResponse<ConversationView> addMembers(AuthUser user, @PathVariable UUID conversationId,
            @Valid @RequestBody AddMembersRequest body) {
        return ApiResponse.of(conversations.addMembers(user.id(), conversationId, body.userIds()));
    }

    @DeleteMapping("/conversations/{conversationId}/participants/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Leave a group (your own id) or remove a member (group admins)")
    void removeMember(AuthUser user, @PathVariable UUID conversationId, @PathVariable UUID userId) {
        conversations.removeMember(user.id(), conversationId, userId);
    }

    @PatchMapping("/conversations/{conversationId}/settings")
    @Operation(summary = "Archive or mute a conversation for yourself")
    ApiResponse<ConversationView> settings(AuthUser user, @PathVariable UUID conversationId,
            @RequestBody SettingsRequest body) {
        return ApiResponse.of(conversations.updateSettings(user.id(), conversationId, body.archived(), body.muted()));
    }

    @PostMapping("/conversations/{conversationId}/read")
    @Operation(summary = "Mark messages up to a sequence number as read")
    ApiResponse<Receipt> read(AuthUser user, @PathVariable UUID conversationId, @Valid @RequestBody ReadRequest body) {
        return ApiResponse.of(conversations.markRead(user.id(), conversationId, body.seq()));
    }

    enum Type { DIRECT, GROUP }

    record CreateConversationRequest(@NotNull Type type, @NotNull @Size(min = 1, max = 99) List<@NotNull UUID> userIds,
            @Size(max = 120) String title) {
    }

    record RenameRequest(@NotNull @Size(min = 1, max = 120) String title) {
    }

    record AddMembersRequest(@NotNull @Size(min = 1, max = 99) List<@NotNull UUID> userIds) {
    }

    record SettingsRequest(Boolean archived, Boolean muted) {
    }

    record ReadRequest(@NotNull @PositiveOrZero Long seq) {
    }
}
