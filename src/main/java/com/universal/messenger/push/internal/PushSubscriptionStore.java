package com.universal.messenger.push.internal;

import com.universal.messenger.shared.Ids;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class PushSubscriptionStore {

    private static final int MAX_PER_USER = 20;

    private final JdbcClient jdbc;

    PushSubscriptionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The endpoint identifies the device: saving it again moves it to the current user and session. */
    @Transactional
    public void save(UUID userId, UUID sessionId, String endpoint, String p256dh, String auth) {
        jdbc.sql("""
                insert into push_subscriptions (id, user_id, session_id, endpoint, p256dh, auth, created_at, updated_at)
                values (:id, :user, :session, :endpoint, :p256dh, :auth, now(), now())
                on conflict (endpoint) do update set user_id = excluded.user_id, session_id = excluded.session_id,
                    p256dh = excluded.p256dh, auth = excluded.auth, updated_at = now()""")
                .param("id", Ids.newId()).param("user", userId).param("session", sessionId)
                .param("endpoint", endpoint).param("p256dh", p256dh).param("auth", auth).update();
        jdbc.sql("""
                delete from push_subscriptions where id in (
                    select id from push_subscriptions where user_id = :user order by updated_at desc offset :max)""")
                .param("user", userId).param("max", MAX_PER_USER).update();
    }

    public void deleteOwn(UUID userId, String endpoint) {
        jdbc.sql("delete from push_subscriptions where user_id = :user and endpoint = :endpoint")
                .param("user", userId).param("endpoint", endpoint).update();
    }

    public void delete(Collection<UUID> ids) {
        if (!ids.isEmpty()) {
            jdbc.sql("delete from push_subscriptions where id in (:ids)").param("ids", ids).update();
        }
    }

    public List<PushSubscription> findByUsers(Collection<UUID> userIds) {
        return jdbc.sql("""
                select id, user_id, session_id, endpoint, p256dh, auth from push_subscriptions where user_id in (:users)""")
                .param("users", userIds).query(PushSubscription.class).list();
    }
}
