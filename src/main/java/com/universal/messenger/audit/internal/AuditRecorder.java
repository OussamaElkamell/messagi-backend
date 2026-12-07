package com.universal.messenger.audit.internal;

import com.universal.messenger.shared.Ids;
import com.universal.messenger.shared.audit.AuditEvent;
import com.universal.messenger.shared.web.ClientInfo;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Persists audit events synchronously inside the publisher's transaction, so an action and
 * its audit record are committed (or rolled back) together.
 */
@Component
class AuditRecorder {

    private final EntityManager entityManager;
    private final JsonMapper json;

    AuditRecorder(EntityManager entityManager, JsonMapper json) {
        this.entityManager = entityManager;
        this.json = json;
    }

    @EventListener
    @Transactional
    void on(AuditEvent event) {
        ClientInfo client = ClientInfo.current();
        Map<String, Object> metadata = event.metadata() == null ? Map.of() : event.metadata();
        entityManager.persist(new AuditLog(Ids.newId(), event.organizationId(), event.actorUserId(), event.action(),
                event.targetType(), event.targetId(), json.writeValueAsString(metadata), client.ipAddress(),
                client.userAgent(), Instant.now().truncatedTo(ChronoUnit.MICROS)));
    }
}
