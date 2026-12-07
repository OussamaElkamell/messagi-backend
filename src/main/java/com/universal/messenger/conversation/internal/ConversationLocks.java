package com.universal.messenger.conversation.internal;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Takes the row lock that serializes sequence allocation, and re-reads the row under it.
 * A plain locking query would return an entity already in the persistence context without
 * refreshing it, so a concurrent send could leave us with a stale {@code last_seq}.
 */
@Component
class ConversationLocks {

    private final EntityManager entityManager;

    ConversationLocks(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    Conversation lock(UUID conversationId) {
        Conversation conversation = entityManager.find(Conversation.class, conversationId);
        if (conversation == null) {
            throw ConversationGuard.notFound();
        }
        // Write pending changes first: refresh would otherwise silently discard them (e.g. a rename
        // made just before a system message is appended under the lock).
        entityManager.flush();
        entityManager.refresh(conversation, LockModeType.PESSIMISTIC_WRITE);
        return conversation;
    }

    /** Reloads an entity whose row was changed by a bulk update in this transaction. */
    void reread(Object entity) {
        entityManager.refresh(entity);
    }
}
