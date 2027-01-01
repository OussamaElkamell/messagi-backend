package com.universal.messenger.conversation.internal;

import com.universal.messenger.conversation.internal.Views.MessageView;
import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.shared.ratelimit.RateLimiter;
import com.universal.messenger.storage.ObjectStorage;
import com.universal.messenger.user.UserService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sending, reading, editing and deleting messages. The send path follows the platform rule:
 * authenticate, authorize, validate, persist, and only then broadcast (after commit).
 */
@Service
public class MessageService {

    static final int MAX_BODY = 4000;
    static final int MAX_ATTACHMENTS = 10;
    static final int MAX_PAGE = 100;
    static final int MAX_PINS = 50;
    static final int MAX_FORWARD_TARGETS = 10;

    private static final Logger log = LoggerFactory.getLogger(MessageService.class);

    private final ConversationGuard guard;
    private final ConversationLocks locks;
    private final ParticipantRepository participants;
    private final MessageRepository messages;
    private final AttachmentRepository attachments;
    private final ReactionStore reactions;
    private final ViewAssembler views;
    private final ConversationEvents events;
    private final PushNotifier notifier;
    private final UserService users;
    private final RateLimiter rateLimiter;
    private final ObjectStorage storage;
    private final JsonMapper json;

    MessageService(ConversationGuard guard, ConversationLocks locks, ParticipantRepository participants,
            MessageRepository messages, AttachmentRepository attachments, ReactionStore reactions,
            ViewAssembler views, ConversationEvents events, PushNotifier notifier, UserService users, RateLimiter rateLimiter, ObjectStorage storage, JsonMapper json) {
        this.guard = guard;
        this.locks = locks;
        this.participants = participants;
        this.messages = messages;
        this.attachments = attachments;
        this.reactions = reactions;
        this.views = views;
        this.events = events;
        this.notifier = notifier;
        this.users = users;
        this.rateLimiter = rateLimiter;
        this.storage = storage;
        this.json = json;
    }

    /**
     * A page of history. {@code before}: older than that seq, newest first (scrolling up).
     * {@code after}: newer than that seq, oldest first (catching up after a reconnect).
     */
    @Transactional(readOnly = true)
    public Page history(UUID userId, UUID conversationId, Long before, Long after, int limit) {
        guard.require(conversationId, userId);
        int size = Math.max(1, Math.min(limit, MAX_PAGE));
        List<Message> page;
        if (after != null) {
            page = messages.findByConversationIdAndSeqGreaterThanOrderBySeqAsc(conversationId, after, Limit.of(size + 1));
        } else {
            page = new ArrayList<>(messages.findByConversationIdAndSeqLessThanOrderBySeqDesc(conversationId,
                    before == null ? Long.MAX_VALUE : before, Limit.of(size + 1)));
        }
        boolean hasMore = page.size() > size;
        List<Message> slice = new ArrayList<>(hasMore ? page.subList(0, size) : page);
        if (after == null) {
            Collections.reverse(slice); // always return oldest → newest
        }
        return new Page(views.messages(slice), hasMore);
    }

    /** Idempotent on {@code clientMessageId}: a retried send returns the message already stored. */
    @Transactional
    public SendResult send(UUID userId, UUID conversationId, SendCommand command) {
        if (command.clientMessageId() != null) {
            Optional<Message> existing = messages.findBySenderUserIdAndClientMessageId(userId, command.clientMessageId());
            if (existing.isPresent()) {
                if (!existing.get().getConversationId().equals(conversationId)) {
                    throw ApiException.conflict("duplicate_client_message_id", "This message id was already used");
                }
                guard.require(conversationId, userId);
                return new SendResult(views.message(existing.get()), false);
            }
        }
        ConversationGuard.Access access = guard.require(conversationId, userId);
        rateLimiter.check("message-send", userId.toString(), 40, Duration.ofSeconds(10));

        String body = normalizeBody(command.body());
        List<UUID> attachmentIds = command.attachmentIds() == null ? List.of()
                : new ArrayList<>(new LinkedHashSet<>(command.attachmentIds()));
        if (body == null && attachmentIds.isEmpty()) {
            throw ApiException.badRequest("empty_message", "Write a message or attach a file");
        }
        if (attachmentIds.size() > MAX_ATTACHMENTS) {
            throw ApiException.badRequest("too_many_attachments", "Attach at most " + MAX_ATTACHMENTS + " files per message");
        }
        requireCanWrite(userId, access.conversation());

        Conversation conversation = locks.lock(conversationId);
        UUID replyToId = null;
        if (command.replyToId() != null) {
            Message replied = messages.findByIdAndConversationId(command.replyToId(), conversationId)
                    .orElseThrow(() -> ApiException.badRequest("invalid_reply", "The message you replied to is not in this conversation"));
            replyToId = replied.getId();
        }
        List<MessageAttachment> files = claimable(attachmentIds, userId, conversationId);

        Instant now = Instant.now();
        long seq = conversation.allocateSeq(now);
        Message message = messages.save(Message.user(conversation, seq, userId, body, replyToId, command.clientMessageId()));
        files.forEach(f -> f.attachTo(message.getId()));
        return new SendResult(announce(message, access.me()), true);
    }

    /** What follows storing any new message from a person: receipts, live updates, notifications. */
    private MessageView announce(Message message, ConversationParticipant sender) {
        UUID conversationId = message.getConversationId();
        messages.flush();
        participants.unarchiveAll(conversationId);
        participants.advanceRead(conversationId, sender.getUserId(), message.getSeq());
        locks.reread(sender);

        MessageView view = views.message(message);
        events.messageCreated(conversationId, view);
        notifier.messageCreated(view);
        return view;
    }

    /**
     * Sends a copy of a message, with its files, to other conversations of the same organization: all of
     * them or none. Each target has its own client id, so a retry never sends twice.
     */
    @Transactional
    public List<MessageView> forward(UUID userId, UUID conversationId, UUID messageId, List<ForwardTarget> targets) {
        ConversationGuard.Access from = guard.require(conversationId, userId);
        Message source = userMessage(conversationId, messageId);
        if (targets.size() > MAX_FORWARD_TARGETS
                || targets.stream().map(ForwardTarget::conversationId).distinct().count() != targets.size()) {
            throw ApiException.badRequest("invalid_targets", "Forward to at most " + MAX_FORWARD_TARGETS + " different conversations");
        }
        rateLimiter.check("message-forward", userId.toString(), 20, Duration.ofMinutes(1));
        List<MessageAttachment> files = attachments.findByMessageIdInOrderByCreatedAtAsc(List.of(messageId));
        List<String> copied = new ArrayList<>();
        afterRollback(() -> copied.forEach(this::deleteObjectQuietly));
        List<MessageView> sent = new ArrayList<>();
        // Always locked in the same order, so two people forwarding at once can't block each other.
        for (ForwardTarget target : targets.stream().sorted(Comparator.comparing(ForwardTarget::conversationId)).toList()) {
            ConversationGuard.Access to = guard.require(target.conversationId(), userId);
            if (!to.conversation().getOrganizationId().equals(from.conversation().getOrganizationId())) {
                throw ConversationGuard.notFound();
            }
            Optional<Message> existing = messages.findBySenderUserIdAndClientMessageId(userId, target.clientMessageId());
            if (existing.isPresent()) {
                if (!existing.get().getConversationId().equals(target.conversationId())) {
                    throw ApiException.conflict("duplicate_client_message_id", "This message id was already used");
                }
                sent.add(views.message(existing.get()));
                continue;
            }
            requireCanWrite(userId, to.conversation());
            Conversation conversation = locks.lock(target.conversationId());
            Message message = messages.save(Message.forwarded(conversation, conversation.allocateSeq(Instant.now()), userId,
                    source.getBody(), target.clientMessageId()));
            for (MessageAttachment file : files) {
                MessageAttachment copy = file.copyTo(conversation, userId, message.getId());
                copied.add(copy.getObjectKey());
                storage.copy(file.getObjectKey(), copy.getObjectKey());
                attachments.save(copy);
            }
            sent.add(announce(message, to.me()));
        }
        return sent;
    }

    /** {@code emoji} null takes the caller's reaction back. */
    @Transactional
    public MessageView react(UUID userId, UUID conversationId, UUID messageId, String emoji) {
        ConversationGuard.Access access = guard.require(conversationId, userId);
        rateLimiter.check("message-react", userId.toString(), 60, Duration.ofMinutes(1));
        if (emoji != null) {
            if (!Emoji.isEmoji(emoji)) {
                throw ApiException.badRequest("invalid_emoji", "React with an emoji");
            }
            requireCanWrite(userId, access.conversation());
        }
        // One at a time per conversation, so the last update sent has everyone's reaction.
        locks.lock(conversationId);
        Message message = userMessage(conversationId, messageId);
        if (emoji == null) {
            reactions.remove(messageId, userId);
        } else {
            reactions.set(messageId, userId, emoji);
        }
        return announceUpdate(message);
    }

    @Transactional
    public MessageView pin(UUID userId, UUID conversationId, UUID messageId, boolean pinned) {
        ConversationGuard.Access access = guard.require(conversationId, userId);
        requireCanWrite(userId, access.conversation());
        locks.lock(conversationId);
        Message message = userMessage(conversationId, messageId);
        if (pinned && message.getPinnedAt() == null) {
            if (messages.findByConversationIdAndPinnedAtIsNotNullOrderByPinnedAtDesc(conversationId).size() >= MAX_PINS) {
                throw ApiException.conflict("too_many_pins", "Unpin a message first: a conversation can have " + MAX_PINS);
            }
            message.pin(userId, Instant.now());
        } else if (!pinned) {
            message.unpin();
        }
        return announceUpdate(message);
    }

    /** Most recently pinned first. */
    @Transactional(readOnly = true)
    public List<MessageView> pins(UUID userId, UUID conversationId) {
        guard.require(conversationId, userId);
        return views.messages(messages.findByConversationIdAndPinnedAtIsNotNullOrderByPinnedAtDesc(conversationId));
    }

    private MessageView announceUpdate(Message message) {
        messages.flush();
        MessageView view = views.message(message);
        events.messageUpdated(message.getConversationId(), view);
        return view;
    }

    private void requireCanWrite(UUID userId, Conversation conversation) {
        if (!conversation.isGroup()) {
            requireCanMessagePartner(userId, conversation.getId());
        }
    }

    private Message userMessage(UUID conversationId, UUID messageId) {
        Message message = messages.findByIdAndConversationId(messageId, conversationId)
                .filter(m -> m.getKind() == MessageKind.USER)
                .orElseThrow(() -> ApiException.notFound("message_not_found", "Message not found"));
        if (message.isDeleted()) {
            throw ApiException.conflict("message_deleted", "This message was deleted");
        }
        return message;
    }

    @Transactional
    public MessageView edit(UUID userId, UUID conversationId, UUID messageId, String newBody) {
        guard.require(conversationId, userId);
        Message message = ownMessage(userId, conversationId, messageId);
        String body = normalizeBody(newBody);
        if (body == null && attachments.findByMessageId(messageId).isEmpty()) {
            throw ApiException.badRequest("empty_message", "A message can't be empty");
        }
        message.edit(body, Instant.now());
        return announceUpdate(message);
    }

    /** Deletes for everyone: the text goes, files are removed from storage, a tombstone keeps its place. */
    @Transactional
    public MessageView delete(UUID userId, UUID conversationId, UUID messageId) {
        guard.require(conversationId, userId);
        Message message = ownMessage(userId, conversationId, messageId);
        message.delete(Instant.now());
        List<MessageAttachment> files = attachments.findByMessageId(messageId);
        attachments.deleteAll(files);
        reactions.removeAll(messageId);
        List<String> keys = files.stream().map(MessageAttachment::getObjectKey).toList();
        afterCommit(() -> keys.forEach(this::deleteObjectQuietly));
        return announceUpdate(message);
    }

    /** Appends a system message (group created, member added...) inside the caller's transaction. */
    @Transactional
    MessageView appendSystem(UUID conversationId, UUID actorId, String event, Map<String, Object> data) {
        Conversation conversation = locks.lock(conversationId);
        Instant now = Instant.now();
        long seq = conversation.allocateSeq(now);
        Message message = messages.save(Message.system(conversation, seq, actorId, event, json.writeValueAsString(data)));
        messages.flush();
        if (actorId != null && participants.advanceRead(conversationId, actorId, seq) > 0) {
            participants.findByConversationIdAndUserId(conversationId, actorId).ifPresent(locks::reread);
        }
        MessageView view = views.message(message);
        events.messageCreated(conversationId, view);
        return view;
    }

    private void requireCanMessagePartner(UUID userId, UUID conversationId) {
        List<UUID> others = participants.findByConversationIdOrderByJoinedAtAsc(conversationId).stream()
                .filter(p -> !p.getUserId().equals(userId))
                .filter(ConversationParticipant::isActive)
                .map(ConversationParticipant::getUserId)
                .toList();
        if (others.isEmpty()) {
            throw ApiException.conflict("recipient_unavailable", "This person is no longer in the organization");
        }
        if (users.blockStatuses(userId, others).values().stream().anyMatch(s -> s.any())) {
            throw ApiException.forbidden("blocked", "You can't send messages in this conversation");
        }
    }

    private List<MessageAttachment> claimable(List<UUID> ids, UUID userId, UUID conversationId) {
        if (ids.isEmpty()) {
            return List.of();
        }
        List<MessageAttachment> found = attachments.findAllById(ids);
        Set<UUID> valid = new LinkedHashSet<>();
        for (MessageAttachment a : found) {
            if (a.getConversationId().equals(conversationId) && userId.equals(a.getUploaderUserId())
                    && a.getStatus() == AttachmentStatus.READY && a.getMessageId() == null) {
                valid.add(a.getId());
            }
        }
        if (valid.size() != ids.size()) {
            throw ApiException.badRequest("invalid_attachment", "One of the files is not ready or can't be attached here");
        }
        // Keep the order the sender chose.
        return ids.stream().map(id -> found.stream().filter(a -> a.getId().equals(id)).findFirst().orElseThrow()).toList();
    }

    private Message ownMessage(UUID userId, UUID conversationId, UUID messageId) {
        Message message = messages.findByIdAndConversationId(messageId, conversationId)
                .orElseThrow(() -> ApiException.notFound("message_not_found", "Message not found"));
        if (message.getKind() != MessageKind.USER || !userId.equals(message.getSenderUserId())) {
            throw ApiException.forbidden("not_your_message", "You can only change your own messages");
        }
        if (message.isDeleted()) {
            throw ApiException.conflict("message_deleted", "This message was deleted");
        }
        return message;
    }

    /** Trims surrounding blank lines/spaces; null when nothing is left. */
    static String normalizeBody(String body) {
        if (body == null) {
            return null;
        }
        String trimmed = body.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_BODY) {
            throw ApiException.badRequest("message_too_long", "Messages can be at most " + MAX_BODY + " characters");
        }
        return trimmed;
    }

    private void deleteObjectQuietly(String key) {
        try {
            storage.delete(key);
        } catch (RuntimeException e) {
            log.warn("Could not delete stored file {}: {}", key, e.getMessage());
        }
    }

    private static void afterRollback(Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    action.run();
                }
            }
        });
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    public record SendCommand(String clientMessageId, String body, UUID replyToId, List<UUID> attachmentIds) {
    }

    public record ForwardTarget(UUID conversationId, String clientMessageId) {
    }

    public record SendResult(MessageView message, boolean created) {
    }

    public record Page(List<MessageView> messages, boolean hasMore) {
    }
}
