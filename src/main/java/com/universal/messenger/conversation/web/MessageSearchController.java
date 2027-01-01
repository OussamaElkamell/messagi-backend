package com.universal.messenger.conversation.web;

import com.universal.messenger.conversation.internal.MessageSearch;
import com.universal.messenger.conversation.internal.MessageSearch.Results;
import com.universal.messenger.conversation.internal.Views.ConversationView;
import com.universal.messenger.conversation.internal.Views.MessageView;
import com.universal.messenger.shared.api.ApiResponse;
import com.universal.messenger.shared.security.AuthUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations/{orgId}/messages/search")
@Tag(name = "Messages")
class MessageSearchController {

    private final MessageSearch search;

    MessageSearchController(MessageSearch search) {
        this.search = search;
    }

    @GetMapping
    @Operation(summary = "Search the caller's messages by text or file name, newest first")
    ApiResponse<Found> search(AuthUser user, @PathVariable UUID orgId, @RequestParam String q,
            @RequestParam(required = false) UUID conversationId, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        Results results = search.search(orgId, user.id(), q, conversationId, cursor, limit);
        Map<String, Object> meta = new HashMap<>();
        meta.put("nextCursor", results.nextCursor());
        return ApiResponse.of(new Found(results.messages(), results.conversations()), meta);
    }

    record Found(List<MessageView> messages, List<ConversationView> conversations) {
    }
}
