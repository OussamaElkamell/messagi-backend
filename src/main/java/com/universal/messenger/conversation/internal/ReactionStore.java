package com.universal.messenger.conversation.internal;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Emoji reactions: at most one per person and message. */
@Repository
class ReactionStore {

    private final JdbcClient jdbc;

    ReactionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void set(UUID messageId, UUID userId, String emoji) {
        jdbc.sql("""
                insert into message_reactions (message_id, user_id, emoji, created_at) values (:message, :user, :emoji, now())
                on conflict (message_id, user_id) do update set emoji = excluded.emoji, created_at = excluded.created_at""")
                .param("message", messageId).param("user", userId).param("emoji", emoji).update();
    }

    void remove(UUID messageId, UUID userId) {
        jdbc.sql("delete from message_reactions where message_id = :message and user_id = :user")
                .param("message", messageId).param("user", userId).update();
    }

    void removeAll(UUID messageId) {
        jdbc.sql("delete from message_reactions where message_id = :message").param("message", messageId).update();
    }

    /** Oldest first, so an emoji keeps its place as others join in. */
    List<Reaction> findByMessages(Collection<UUID> messageIds) {
        return messageIds.isEmpty() ? List.of() : jdbc.sql("""
                select message_id, user_id, emoji from message_reactions where message_id in (:messages)
                order by created_at, user_id""").param("messages", messageIds).query(Reaction.class).list();
    }

    record Reaction(UUID messageId, UUID userId, String emoji) {
    }
}
