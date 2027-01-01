package com.universal.messenger.conversation.internal;

import com.universal.messenger.conversation.internal.Views.AttachmentView;
import com.universal.messenger.conversation.internal.Views.BlockView;
import com.universal.messenger.conversation.internal.Views.ConversationView;
import com.universal.messenger.conversation.internal.Views.MessagePreview;
import com.universal.messenger.conversation.internal.Views.MessageView;
import com.universal.messenger.conversation.internal.Views.ParticipantView;
import com.universal.messenger.conversation.internal.Views.ReactionView;
import com.universal.messenger.conversation.internal.Views.ReplyPreview;
import com.universal.messenger.conversation.internal.Views.UserRef;
import com.universal.messenger.storage.ObjectStorage;
import com.universal.messenger.user.BlockStatus;
import com.universal.messenger.user.UserService;
import com.universal.messenger.user.UserSummary;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Builds API views in a fixed number of queries per page (no N+1). */
@Component
class ViewAssembler {

    private static final int PREVIEW_LENGTH = 160;

    private final ParticipantRepository participants;
    private final MessageRepository messages;
    private final AttachmentRepository attachments;
    private final ReactionStore reactions;
    private final UserService users;
    private final ObjectStorage storage;
    private final AttachmentProperties attachmentProps;
    private final JsonMapper json;

    ViewAssembler(ParticipantRepository participants, MessageRepository messages, AttachmentRepository attachments,
            ReactionStore reactions, UserService users, ObjectStorage storage, AttachmentProperties attachmentProps, JsonMapper json) {
        this.participants = participants;
        this.messages = messages;
        this.attachments = attachments;
        this.reactions = reactions;
        this.users = users;
        this.storage = storage;
        this.attachmentProps = attachmentProps;
        this.json = json;
    }

    @Transactional(readOnly = true)
    ConversationView conversation(UUID viewerId, Conversation conversation) {
        return conversations(viewerId, List.of(conversation)).get(0);
    }

    @Transactional(readOnly = true)
    List<ConversationView> conversations(UUID viewerId, List<Conversation> list) {
        if (list.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = list.stream().map(Conversation::getId).toList();
        Map<UUID, List<ConversationParticipant>> byConversation = participants.findByConversationIdIn(ids).stream()
                .collect(Collectors.groupingBy(ConversationParticipant::getConversationId));
        Map<UUID, Message> lastMessages = messages.findLastMessages(ids).stream()
                .collect(Collectors.toMap(Message::getConversationId, Function.identity()));
        Map<UUID, List<MessageAttachment>> lastAttachments = attachments.findByMessageIdInOrderByCreatedAtAsc(
                        lastMessages.values().stream().map(Message::getId).toList()).stream()
                .collect(Collectors.groupingBy(MessageAttachment::getMessageId));

        Set<UUID> userIds = new HashSet<>();
        byConversation.values().forEach(ps -> ps.forEach(p -> userIds.add(p.getUserId())));
        lastMessages.values().forEach(m -> addIfPresent(userIds, m.getSenderUserId()));
        Map<UUID, UserSummary> profiles = users.getSummaries(userIds);

        Set<UUID> directPartners = new HashSet<>();
        for (Conversation c : list) {
            if (!c.isGroup()) {
                byConversation.getOrDefault(c.getId(), List.of()).stream()
                        .map(ConversationParticipant::getUserId)
                        .filter(id -> !id.equals(viewerId))
                        .forEach(directPartners::add);
            }
        }
        Map<UUID, BlockStatus> blocks = users.blockStatuses(viewerId, directPartners);

        List<ConversationView> views = new ArrayList<>(list.size());
        for (Conversation c : list) {
            List<ConversationParticipant> ps = byConversation.getOrDefault(c.getId(), List.of());
            ConversationParticipant me = ps.stream().filter(p -> p.getUserId().equals(viewerId)).findFirst().orElseThrow();
            List<ParticipantView> participantViews = ps.stream()
                    // Groups list current members; a direct chat keeps showing the other person.
                    .filter(p -> !c.isGroup() || p.isActive())
                    .sorted(Comparator.comparing(ConversationParticipant::getJoinedAt))
                    .map(p -> participant(p, profiles.get(p.getUserId())))
                    .filter(Objects::nonNull)
                    .toList();
            BlockView blocked = null;
            if (!c.isGroup()) {
                BlockStatus status = ps.stream().map(ConversationParticipant::getUserId).filter(id -> !id.equals(viewerId))
                        .findFirst().map(id -> blocks.getOrDefault(id, BlockStatus.NONE)).orElse(BlockStatus.NONE);
                blocked = new BlockView(status.blockedByMe(), status.blockedMe());
            }
            Message last = lastMessages.get(c.getId());
            views.add(new ConversationView(c.getId(), c.getOrganizationId(), c.getType(), c.getTitle(), c.getCreatedAt(),
                    c.getLastActivityAt(), c.getLastSeq(), Math.max(0, c.getLastSeq() - me.getLastReadSeq()),
                    me.isArchived(), me.isMuted(), me.getRole(), participantViews,
                    last == null ? null : preview(last, lastAttachments.getOrDefault(last.getId(), List.of()), profiles),
                    blocked));
        }
        return views;
    }

    @Transactional(readOnly = true)
    MessageView message(Message message) {
        return messages(List.of(message)).get(0);
    }

    @Transactional(readOnly = true)
    List<MessageView> messages(List<Message> list) {
        if (list.isEmpty()) {
            return List.of();
        }
        Set<UUID> replyIds = list.stream().map(Message::getReplyToId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, Message> replies = replyIds.isEmpty() ? Map.of()
                : messages.findAllById(replyIds).stream().collect(Collectors.toMap(Message::getId, Function.identity()));

        List<UUID> messageIds = new ArrayList<>(list.stream().map(Message::getId).toList());
        messageIds.addAll(replies.keySet());
        Map<UUID, List<MessageAttachment>> files = attachments.findByMessageIdInOrderByCreatedAtAsc(messageIds).stream()
                .collect(Collectors.groupingBy(MessageAttachment::getMessageId));

        Map<UUID, List<ReactionStore.Reaction>> reacted = reactions.findByMessages(list.stream().map(Message::getId).toList())
                .stream().collect(Collectors.groupingBy(ReactionStore.Reaction::messageId));

        Set<UUID> userIds = new HashSet<>();
        reacted.values().forEach(rs -> rs.forEach(r -> userIds.add(r.userId())));
        list.forEach(m -> addIfPresent(userIds, m.getSenderUserId()));
        replies.values().forEach(m -> addIfPresent(userIds, m.getSenderUserId()));
        Map<UUID, UserSummary> profiles = users.getSummaries(userIds);

        List<MessageView> views = new ArrayList<>(list.size());
        for (Message m : list) {
            UserSummary sender = m.getSenderUserId() == null ? null : profiles.get(m.getSenderUserId());
            Message reply = m.getReplyToId() == null ? null : replies.get(m.getReplyToId());
            List<AttachmentView> attachmentViews = m.isDeleted() ? List.of()
                    : files.getOrDefault(m.getId(), List.of()).stream().map(this::attachment).toList();
            views.add(new MessageView(m.getId(), m.getConversationId(), m.getSeq(), m.getKind(),
                    sender == null ? null : new UserRef(sender.id(), sender.displayName(), sender.avatarUrl()),
                    m.getBody(), m.getSystemEvent(), systemData(m),
                    reply == null ? null : replyPreview(reply, files.getOrDefault(reply.getId(), List.of()), profiles),
                    attachmentViews, m.getClientMessageId(), m.getCreatedAt(), m.getEditedAt(), m.isDeleted(),
                    m.isForwarded(), m.getPinnedAt(), reactionViews(reacted.getOrDefault(m.getId(), List.of()), profiles)));
        }
        return views;
    }

    private static List<ReactionView> reactionViews(List<ReactionStore.Reaction> list, Map<UUID, UserSummary> profiles) {
        Map<String, List<UserRef>> byEmoji = new LinkedHashMap<>();
        for (ReactionStore.Reaction r : list) {
            UserSummary user = profiles.get(r.userId());
            if (user != null) {
                byEmoji.computeIfAbsent(r.emoji(), e -> new ArrayList<>())
                        .add(new UserRef(user.id(), user.displayName(), user.avatarUrl()));
            }
        }
        return byEmoji.entrySet().stream().map(e -> new ReactionView(e.getKey(), e.getValue())).toList();
    }

    /** Attachment metadata with a short-lived signed download URL (READY files only). */
    AttachmentView attachment(MessageAttachment a) {
        String url = a.getStatus() == AttachmentStatus.READY
                ? storage.presignDownload(a.getObjectKey(), a.getFileName(), a.getContentType(),
                        AttachmentPolicy.inlineDisplay(a.getKind()), attachmentProps.downloadUrlTtl())
                : null;
        return new AttachmentView(a.getId(), a.getKind(), a.getFileName(), a.getContentType(), a.getSizeBytes(),
                a.getWidth(), a.getHeight(), url, a.getDurationMs(), a.getWaveform());
    }

    private static ParticipantView participant(ConversationParticipant p, UserSummary profile) {
        if (profile == null) {
            return null;
        }
        return new ParticipantView(p.getUserId(), profile.displayName(), profile.email(), profile.avatarUrl(), p.getRole(),
                p.isActive(), p.getLastReadSeq(), p.getLastDeliveredSeq());
    }

    private MessagePreview preview(Message m, List<MessageAttachment> files, Map<UUID, UserSummary> profiles) {
        UserSummary sender = m.getSenderUserId() == null ? null : profiles.get(m.getSenderUserId());
        return new MessagePreview(m.getId(), m.getSeq(), m.getKind(), m.getSenderUserId(),
                sender == null ? null : sender.displayName(), truncate(m.getBody()), m.getSystemEvent(), systemData(m),
                m.isDeleted() ? 0 : files.size(), m.isDeleted() || files.isEmpty() ? null : files.get(0).getKind(),
                voice(m, files), m.isDeleted(), m.getCreatedAt());
    }

    private static ReplyPreview replyPreview(Message m, List<MessageAttachment> files, Map<UUID, UserSummary> profiles) {
        UserSummary sender = m.getSenderUserId() == null ? null : profiles.get(m.getSenderUserId());
        return new ReplyPreview(m.getId(), m.getSeq(), m.getSenderUserId(), sender == null ? null : sender.displayName(),
                truncate(m.getBody()), m.isDeleted(), m.isDeleted() || files.isEmpty() ? null : files.get(0).getKind(),
                voice(m, files));
    }

    private static boolean voice(Message m, List<MessageAttachment> files) {
        return !m.isDeleted() && !files.isEmpty() && files.get(0).isVoice();
    }

    private JsonNode systemData(Message m) {
        return m.getSystemData() == null ? null : json.readTree(m.getSystemData());
    }

    private static String truncate(String body) {
        if (body == null || body.length() <= PREVIEW_LENGTH) {
            return body;
        }
        return body.substring(0, PREVIEW_LENGTH) + "…";
    }

    private static void addIfPresent(Collection<UUID> target, UUID id) {
        if (id != null) {
            target.add(id);
        }
    }
}
