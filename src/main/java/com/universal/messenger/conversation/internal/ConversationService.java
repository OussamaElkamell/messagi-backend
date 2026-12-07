package com.universal.messenger.conversation.internal;

import com.universal.messenger.conversation.internal.Views.ConversationView;
import com.universal.messenger.conversation.internal.Views.Receipt;
import com.universal.messenger.conversation.internal.Views.Typing;
import com.universal.messenger.organization.OrganizationAccess;
import com.universal.messenger.organization.OrganizationMemberRemoved;
import com.universal.messenger.shared.api.Cursor;
import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.shared.ratelimit.RateLimiter;
import com.universal.messenger.user.BlockStatus;
import com.universal.messenger.user.UserService;
import com.universal.messenger.user.UserSummary;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Conversations: listing, direct and group creation, group membership, and per-user state. */
@Service
public class ConversationService {

    static final int MAX_GROUP_SIZE = 100;
    static final int MAX_PAGE = 50;

    public enum Filter { ALL, UNREAD, GROUPS, ARCHIVED }

    private final ConversationGuard guard;
    private final ConversationLocks locks;
    private final ConversationRepository conversations;
    private final ParticipantRepository participants;
    private final MessageService messages;
    private final ViewAssembler views;
    private final ConversationEvents events;
    private final OrganizationAccess organizations;
    private final UserService users;
    private final RateLimiter rateLimiter;

    ConversationService(ConversationGuard guard, ConversationLocks locks, ConversationRepository conversations,
            ParticipantRepository participants, MessageService messages, ViewAssembler views, ConversationEvents events,
            OrganizationAccess organizations, UserService users, RateLimiter rateLimiter) {
        this.guard = guard;
        this.locks = locks;
        this.conversations = conversations;
        this.participants = participants;
        this.messages = messages;
        this.views = views;
        this.events = events;
        this.organizations = organizations;
        this.users = users;
        this.rateLimiter = rateLimiter;
    }

    @Transactional(readOnly = true)
    public ListPage list(UUID orgId, UUID userId, Filter filter, String query, String cursor, int limit) {
        organizations.requireMember(orgId, userId);
        int size = Math.max(1, Math.min(limit, MAX_PAGE));
        Cursor after = cursor == null || cursor.isBlank() ? null : Cursor.decode(cursor);
        List<UUID> ids = conversations.findPageIds(orgId, userId, filter == Filter.ARCHIVED, filter == Filter.GROUPS,
                filter == Filter.UNREAD, likePattern(query), after != null,
                after == null ? Instant.EPOCH : after.timestamp(), after == null ? new UUID(0, 0) : after.id(), size + 1);
        boolean hasMore = ids.size() > size;
        List<UUID> pageIds = hasMore ? ids.subList(0, size) : ids;
        Map<UUID, Conversation> byId = conversations.findAllById(pageIds).stream()
                .collect(Collectors.toMap(Conversation::getId, Function.identity()));
        List<Conversation> ordered = pageIds.stream().map(byId::get).toList();
        String next = null;
        if (hasMore) {
            Conversation last = ordered.get(ordered.size() - 1);
            next = new Cursor(last.getLastActivityAt(), last.getId()).encode();
        }
        return new ListPage(views.conversations(userId, ordered), next);
    }

    @Transactional(readOnly = true)
    public ConversationView get(UUID userId, UUID conversationId) {
        return views.conversation(userId, guard.require(conversationId, userId).conversation());
    }

    @Transactional(readOnly = true)
    public long unreadCount(UUID orgId, UUID userId) {
        organizations.requireMember(orgId, userId);
        return conversations.countUnread(orgId, userId);
    }

    /** Opens the direct conversation with another member, creating it the first time. */
    @Transactional
    public Created openDirect(UUID orgId, UUID userId, UUID otherUserId) {
        organizations.requireMember(orgId, userId);
        if (otherUserId == null || otherUserId.equals(userId)) {
            throw ApiException.badRequest("invalid_participants", "Choose someone else to message");
        }
        requireMembers(orgId, Set.of(otherUserId));
        if (users.blockStatuses(userId, List.of(otherUserId)).getOrDefault(otherUserId, BlockStatus.NONE).any()) {
            throw ApiException.forbidden("blocked", "You can't message this person");
        }
        Optional<Conversation> existing = conversations.findByOrganizationIdAndDirectKey(orgId, Conversation.directKey(userId, otherUserId));
        if (existing.isPresent()) {
            Conversation c = existing.get();
            // Both people are in the org again (checked above): restore either one who had been dropped.
            for (UUID id : List.of(userId, otherUserId)) {
                participants.findByConversationIdAndUserId(c.getId(), id)
                        .filter(p -> !p.isActive())
                        .ifPresent(p -> p.rejoin(Instant.now(), c.getLastSeq()));
            }
            return new Created(views.conversation(userId, c), false);
        }
        rateLimiter.check("conversation-create", userId.toString(), 60, Duration.ofHours(1));
        Instant now = Instant.now();
        Conversation c = conversations.save(Conversation.direct(orgId, userId, otherUserId, userId, now));
        participants.save(new ConversationParticipant(c.getId(), userId, ParticipantRole.MEMBER, now, 0));
        participants.save(new ConversationParticipant(c.getId(), otherUserId, ParticipantRole.MEMBER, now, 0));
        participants.flush();
        // The other person learns about it with the first message (message.created).
        events.conversationUpdated(List.of(userId), c.getId());
        return new Created(views.conversation(userId, c), true);
    }

    @Transactional
    public Created createGroup(UUID orgId, UUID userId, String title, List<UUID> memberIds) {
        organizations.requireMember(orgId, userId);
        rateLimiter.check("conversation-create", userId.toString(), 60, Duration.ofHours(1));
        String name = normalizeTitle(title);
        Set<UUID> others = new LinkedHashSet<>(memberIds == null ? List.of() : memberIds);
        others.remove(userId);
        if (others.isEmpty()) {
            throw ApiException.badRequest("invalid_participants", "Add at least one other person to the group");
        }
        if (others.size() + 1 > MAX_GROUP_SIZE) {
            throw ApiException.badRequest("group_too_large", "Groups can have at most " + MAX_GROUP_SIZE + " members");
        }
        requireMembers(orgId, others);

        Instant now = Instant.now();
        Conversation c = conversations.save(Conversation.group(orgId, name, userId, now));
        participants.save(new ConversationParticipant(c.getId(), userId, ParticipantRole.ADMIN, now, 0));
        others.forEach(id -> participants.save(new ConversationParticipant(c.getId(), id, ParticipantRole.MEMBER, now, 0)));
        participants.flush();
        messages.appendSystem(c.getId(), userId, "group.created", Map.of("title", name, "actorName", nameOf(userId)));
        events.conversationUpdatedForAll(c.getId());
        return new Created(views.conversation(userId, conversations.findById(c.getId()).orElseThrow()), true);
    }

    @Transactional
    public ConversationView rename(UUID userId, UUID conversationId, String title) {
        Conversation c = requireGroup(userId, conversationId);
        String name = normalizeTitle(title);
        if (name.equals(c.getTitle())) {
            return views.conversation(userId, c);
        }
        locks.lock(conversationId).rename(name);
        messages.appendSystem(conversationId, userId, "group.renamed", Map.of("title", name, "actorName", nameOf(userId)));
        events.conversationUpdatedForAll(conversationId);
        return views.conversation(userId, c);
    }

    /** Any member may add people from the same organization. */
    @Transactional
    public ConversationView addMembers(UUID userId, UUID conversationId, List<UUID> userIds) {
        Conversation c = requireGroup(userId, conversationId);
        Set<UUID> requested = new LinkedHashSet<>(userIds == null ? List.of() : userIds);
        requested.remove(userId);
        if (requested.isEmpty()) {
            throw ApiException.badRequest("invalid_participants", "Choose people to add");
        }
        requireMembers(c.getOrganizationId(), requested);
        Conversation locked = locks.lock(conversationId);
        Map<UUID, ConversationParticipant> current = participants.findByConversationIdOrderByJoinedAtAsc(conversationId).stream()
                .collect(Collectors.toMap(ConversationParticipant::getUserId, Function.identity()));
        long activeCount = current.values().stream().filter(ConversationParticipant::isActive).count();
        Instant now = Instant.now();
        List<UUID> added = new ArrayList<>();
        for (UUID id : requested) {
            ConversationParticipant existing = current.get(id);
            if (existing != null && existing.isActive()) {
                continue;
            }
            if (activeCount + added.size() + 1 > MAX_GROUP_SIZE) {
                throw ApiException.badRequest("group_too_large", "Groups can have at most " + MAX_GROUP_SIZE + " members");
            }
            if (existing != null) {
                existing.rejoin(now, locked.getLastSeq());
            } else {
                participants.save(new ConversationParticipant(conversationId, id, ParticipantRole.MEMBER, now, locked.getLastSeq()));
            }
            added.add(id);
        }
        participants.flush();
        if (!added.isEmpty()) {
            Map<UUID, UserSummary> profiles = users.getSummaries(added);
            List<Map<String, Object>> people = added.stream()
                    .map(id -> Map.<String, Object>of("id", id, "name", profiles.get(id).displayName()))
                    .toList();
            messages.appendSystem(conversationId, userId, "group.members_added", Map.of("actorName", nameOf(userId), "users", people));
            events.conversationUpdatedForAll(conversationId);
        }
        return views.conversation(userId, c);
    }

    /** Removing yourself is leaving; removing someone else needs the group admin role. */
    @Transactional
    public void removeMember(UUID userId, UUID conversationId, UUID targetUserId) {
        ConversationGuard.Access access = guard.require(conversationId, userId);
        if (!access.conversation().isGroup()) {
            throw ApiException.badRequest("not_a_group", "You can't leave a direct conversation. Archive it instead.");
        }
        boolean leaving = targetUserId.equals(userId);
        if (!leaving && access.me().getRole() != ParticipantRole.ADMIN) {
            throw ApiException.forbidden("not_group_admin", "Only group admins can remove members");
        }
        ConversationParticipant target = participants.findByConversationIdAndUserId(conversationId, targetUserId)
                .filter(ConversationParticipant::isActive)
                .orElseThrow(() -> ApiException.notFound("participant_not_found", "This person is not in the group"));
        locks.lock(conversationId);
        Map<String, Object> data = leaving
                ? Map.of("actorName", nameOf(userId))
                : Map.of("actorName", nameOf(userId), "userId", targetUserId, "userName", nameOf(targetUserId));
        // The system message is written while the person is still a member, so they see it too.
        messages.appendSystem(conversationId, userId, leaving ? "group.member_left" : "group.member_removed", data);
        dropParticipant(target, conversationId);
    }

    @Transactional
    public ConversationView updateSettings(UUID userId, UUID conversationId, Boolean archived, Boolean muted) {
        ConversationGuard.Access access = guard.require(conversationId, userId);
        ConversationParticipant me = access.me();
        if (archived != null) {
            me.setArchived(archived, Instant.now());
        }
        if (muted != null) {
            me.setMuted(muted);
        }
        participants.flush();
        events.conversationUpdated(List.of(userId), conversationId);
        return views.conversation(userId, access.conversation());
    }

    /** Read up to {@code seq}; broadcasts the new receipt to the conversation. */
    @Transactional
    public Receipt markRead(UUID userId, UUID conversationId, long seq) {
        guard.require(conversationId, userId);
        boolean moved = participants.advanceRead(conversationId, userId, seq) > 0;
        Receipt receipt = receiptOf(conversationId, userId);
        if (moved) {
            events.receipt(receipt);
        }
        return receipt;
    }

    /** Delivery acknowledgements from a client, batched across conversations. */
    @Transactional
    public void markDelivered(UUID userId, Map<UUID, Long> upTo) {
        upTo.forEach((conversationId, seq) -> {
            try {
                guard.require(conversationId, userId);
            } catch (ApiException e) {
                return; // not a participant (anymore): ignore silently
            }
            if (participants.advanceDelivered(conversationId, userId, seq) > 0) {
                events.receipt(receiptOf(conversationId, userId));
            }
        });
    }

    @Transactional(readOnly = true)
    public void typing(UUID userId, UUID conversationId, boolean typing) {
        guard.require(conversationId, userId);
        List<UUID> others = participants.findActiveUserIds(conversationId).stream().filter(id -> !id.equals(userId)).toList();
        events.typing(others, new Typing(conversationId, userId, typing));
    }

    /** A user who leaves an organization leaves all of its conversations. */
    @EventListener
    @Transactional
    public void onMemberRemoved(OrganizationMemberRemoved event) {
        for (ConversationParticipant p : participants.findActiveInOrganization(event.organizationId(), event.userId())) {
            dropParticipant(p, p.getConversationId());
        }
    }

    private void dropParticipant(ConversationParticipant target, UUID conversationId) {
        boolean wasAdmin = target.getRole() == ParticipantRole.ADMIN;
        target.leave(Instant.now());
        participants.flush();
        List<ConversationParticipant> remaining = participants.findByConversationIdOrderByJoinedAtAsc(conversationId).stream()
                .filter(ConversationParticipant::isActive).toList();
        // A group always keeps an admin: hand the role to the longest-standing member.
        if (wasAdmin && !remaining.isEmpty() && remaining.stream().noneMatch(p -> p.getRole() == ParticipantRole.ADMIN)) {
            remaining.stream().min(Comparator.comparing(ConversationParticipant::getJoinedAt)).ifPresent(ConversationParticipant::promote);
        }
        participants.flush();
        events.conversationRemoved(List.of(target.getUserId()), conversationId);
        events.conversationUpdated(remaining.stream().map(ConversationParticipant::getUserId).toList(), conversationId);
    }

    private Conversation requireGroup(UUID userId, UUID conversationId) {
        Conversation c = guard.require(conversationId, userId).conversation();
        if (!c.isGroup()) {
            throw ApiException.badRequest("not_a_group", "Only group conversations can be changed this way");
        }
        return c;
    }

    private void requireMembers(UUID orgId, Set<UUID> userIds) {
        if (!organizations.memberUserIds(orgId, userIds).containsAll(userIds)) {
            throw ApiException.badRequest("not_organization_member", "Everyone must be a member of this organization");
        }
    }

    private Receipt receiptOf(UUID conversationId, UUID userId) {
        ConversationParticipant p = participants.findByConversationIdAndUserId(conversationId, userId).orElseThrow();
        locks.reread(p);
        return new Receipt(conversationId, userId, p.getLastReadSeq(), p.getLastDeliveredSeq());
    }

    private String nameOf(UUID userId) {
        UserSummary s = users.getSummaries(List.of(userId)).get(userId);
        return s == null ? "Someone" : s.displayName();
    }

    private static String normalizeTitle(String title) {
        String t = title == null ? "" : title.strip();
        if (t.isEmpty() || t.length() > 120) {
            throw ApiException.badRequest("invalid_title", "Group names must be 1 to 120 characters");
        }
        return t;
    }

    /** ILIKE pattern for a search, with the user's own wildcards escaped; "" means no search. */
    static String likePattern(String query) {
        if (query == null || query.isBlank()) {
            return "";
        }
        String q = query.strip();
        if (q.length() > 100) {
            q = q.substring(0, 100);
        }
        return "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    public record ListPage(List<ConversationView> conversations, String nextCursor) {
    }

    public record Created(ConversationView conversation, boolean created) {
    }
}
