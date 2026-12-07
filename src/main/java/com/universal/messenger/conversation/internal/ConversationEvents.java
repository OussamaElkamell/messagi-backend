package com.universal.messenger.conversation.internal;

import com.universal.messenger.conversation.internal.Views.MessageView;
import com.universal.messenger.conversation.internal.Views.Receipt;
import com.universal.messenger.conversation.internal.Views.Typing;
import com.universal.messenger.realtime.RealtimePublisher;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Real-time notifications of conversation changes, sent to each participant's private queue.
 * Per-viewer data (unread counts, archive) is not pushed: {@code conversation.updated} tells
 * clients to refetch that one conversation, which keeps every payload correct for its reader.
 */
@Component
class ConversationEvents {

    private final RealtimePublisher publisher;
    private final ParticipantRepository participants;

    ConversationEvents(RealtimePublisher publisher, ParticipantRepository participants) {
        this.publisher = publisher;
        this.participants = participants;
    }

    void messageCreated(UUID conversationId, MessageView message) {
        publisher.toUsers(participants.findActiveUserIds(conversationId), "message.created", message);
    }

    void messageUpdated(UUID conversationId, MessageView message) {
        publisher.toUsers(participants.findActiveUserIds(conversationId), "message.updated", message);
    }

    void receipt(Receipt receipt) {
        publisher.toUsers(participants.findActiveUserIds(receipt.conversationId()), "receipt.updated", receipt);
    }

    void typing(Collection<UUID> recipients, Typing typing) {
        publisher.toUsers(recipients, "typing", typing);
    }

    void conversationUpdated(Collection<UUID> userIds, UUID conversationId) {
        publisher.toUsers(userIds, "conversation.updated", Map.of("conversationId", conversationId));
    }

    void conversationUpdatedForAll(UUID conversationId) {
        conversationUpdated(participants.findActiveUserIds(conversationId), conversationId);
    }

    void conversationRemoved(Collection<UUID> userIds, UUID conversationId) {
        publisher.toUsers(userIds, "conversation.removed", Map.of("conversationId", conversationId));
    }
}
