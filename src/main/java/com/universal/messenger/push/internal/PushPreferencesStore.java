package com.universal.messenger.push.internal;

import com.universal.messenger.push.PushPreferences;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PushPreferencesStore {

    private final JdbcClient jdbc;

    PushPreferencesStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Every requested user is in the result: people who never chose get the defaults. */
    public Map<UUID, PushPreferences> find(Collection<UUID> userIds) {
        Map<UUID, PushPreferences> found = new HashMap<>();
        if (userIds.isEmpty()) {
            return found;
        }
        userIds.forEach(id -> found.put(id, PushPreferences.DEFAULT));
        jdbc.sql("""
                select user_id, direct_messages, group_messages, calls, show_preview from notification_preferences
                where user_id in (:users)""").param("users", userIds)
                .query(rs -> {
                    found.put(rs.getObject("user_id", UUID.class), new PushPreferences(rs.getBoolean("direct_messages"),
                            rs.getBoolean("group_messages"), rs.getBoolean("calls"), rs.getBoolean("show_preview")));
                });
        return found;
    }

    public void save(UUID userId, PushPreferences p) {
        jdbc.sql("""
                insert into notification_preferences (user_id, direct_messages, group_messages, calls, show_preview, updated_at)
                values (:user, :direct, :group, :calls, :preview, now())
                on conflict (user_id) do update set direct_messages = excluded.direct_messages,
                    group_messages = excluded.group_messages, calls = excluded.calls,
                    show_preview = excluded.show_preview, updated_at = now()""")
                .param("user", userId).param("direct", p.directMessages()).param("group", p.groupMessages())
                .param("calls", p.calls()).param("preview", p.showPreview()).update();
    }
}
