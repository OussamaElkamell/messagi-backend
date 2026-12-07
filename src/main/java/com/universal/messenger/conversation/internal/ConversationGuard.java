package com.universal.messenger.conversation.internal;

import com.universal.messenger.organization.OrganizationAccess;
import com.universal.messenger.shared.error.ApiException;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The access rule for everything inside a conversation: the caller must be an active
 * participant AND still a member of the conversation's organization. Anyone else gets 404,
 * so conversation ids from other users or tenants reveal nothing.
 */
@Component
class ConversationGuard {

    private final ConversationRepository conversations;
    private final ParticipantRepository participants;
    private final OrganizationAccess organizations;

    ConversationGuard(ConversationRepository conversations, ParticipantRepository participants, OrganizationAccess organizations) {
        this.conversations = conversations;
        this.participants = participants;
        this.organizations = organizations;
    }

    @Transactional(readOnly = true)
    Access require(UUID conversationId, UUID userId) {
        Conversation conversation = conversations.findById(conversationId).orElseThrow(ConversationGuard::notFound);
        ConversationParticipant me = participants.findByConversationIdAndUserId(conversationId, userId)
                .filter(ConversationParticipant::isActive)
                .orElseThrow(ConversationGuard::notFound);
        try {
            organizations.requireMember(conversation.getOrganizationId(), userId);
        } catch (ApiException e) {
            throw notFound();
        }
        return new Access(conversation, me);
    }

    static ApiException notFound() {
        return ApiException.notFound("conversation_not_found", "Conversation not found");
    }

    record Access(Conversation conversation, ConversationParticipant me) {
    }
}
