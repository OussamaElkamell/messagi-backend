package com.universal.messenger.conversation.internal;

import com.universal.messenger.conversation.internal.Views.ConversationView;
import com.universal.messenger.conversation.internal.Views.MessageView;
import com.universal.messenger.organization.OrganizationAccess;
import com.universal.messenger.shared.api.Cursor;
import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.shared.ratelimit.RateLimiter;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Finds messages by their text or the name of an attached file, only in conversations the caller is part of. */
@Service
public class MessageSearch {

    private static final int MIN_LENGTH = 2;
    private static final int MAX_PAGE = 50;

    private final OrganizationAccess organizations;
    private final ConversationGuard guard;
    private final MessageRepository messages;
    private final ConversationRepository conversations;
    private final ViewAssembler views;
    private final RateLimiter rateLimiter;

    MessageSearch(OrganizationAccess organizations, ConversationGuard guard, MessageRepository messages,
            ConversationRepository conversations, ViewAssembler views, RateLimiter rateLimiter) {
        this.organizations = organizations;
        this.guard = guard;
        this.messages = messages;
        this.conversations = conversations;
        this.views = views;
        this.rateLimiter = rateLimiter;
    }

    /** Newest first. {@code conversationId} null searches everywhere in the organization. */
    @Transactional(readOnly = true)
    public Results search(UUID orgId, UUID userId, String query, UUID conversationId, String cursor, int limit) {
        organizations.requireMember(orgId, userId);
        if (conversationId != null) {
            guard.require(conversationId, userId);
        }
        if (query == null || query.strip().length() < MIN_LENGTH) {
            throw ApiException.badRequest("query_too_short", "Type at least " + MIN_LENGTH + " characters to search");
        }
        rateLimiter.check("message-search", userId.toString(), 60, Duration.ofMinutes(1));
        int size = Math.max(1, Math.min(limit, MAX_PAGE));
        Cursor after = cursor == null || cursor.isBlank() ? null : Cursor.decode(cursor);
        List<UUID> ids = messages.search(orgId, userId, ConversationService.likePattern(query), conversationId == null,
                conversationId == null ? new UUID(0, 0) : conversationId, after != null,
                after == null ? Instant.EPOCH : after.timestamp(), after == null ? new UUID(0, 0) : after.id(), size + 1);
        boolean hasMore = ids.size() > size;
        List<UUID> page = hasMore ? ids.subList(0, size) : ids;
        Map<UUID, Message> byId = messages.findAllById(page).stream().collect(Collectors.toMap(Message::getId, Function.identity()));
        List<Message> found = page.stream().map(byId::get).toList();
        String next = null;
        if (hasMore) {
            Message last = found.get(found.size() - 1);
            next = new Cursor(last.getCreatedAt(), last.getId()).encode();
        }
        List<UUID> conversationIds = List.copyOf(found.stream().map(Message::getConversationId)
                .collect(Collectors.toCollection(LinkedHashSet::new)));
        return new Results(views.messages(found), views.conversations(userId, conversations.findAllById(conversationIds)), next);
    }

    /** {@code conversations}: the ones the found messages belong to, so results can say where they are. */
    public record Results(List<MessageView> messages, List<ConversationView> conversations, String nextCursor) {
    }
}
