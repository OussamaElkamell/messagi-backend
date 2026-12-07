package com.universal.messenger.audit.web;

import com.universal.messenger.audit.internal.AuditLog;
import com.universal.messenger.audit.internal.AuditLogRepository;
import com.universal.messenger.organization.OrganizationAccess;
import com.universal.messenger.organization.OrganizationRole;
import com.universal.messenger.shared.api.ApiResponse;
import com.universal.messenger.shared.api.Cursor;
import com.universal.messenger.shared.security.AuthUser;
import com.universal.messenger.user.UserService;
import com.universal.messenger.user.UserSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@RestController
@Tag(name = "Audit log")
class AuditController {

    private final AuditLogRepository logs;
    private final OrganizationAccess access;
    private final UserService users;
    private final JsonMapper json;

    AuditController(AuditLogRepository logs, OrganizationAccess access, UserService users, JsonMapper json) {
        this.logs = logs;
        this.access = access;
        this.users = users;
        this.json = json;
    }

    @GetMapping("/api/v1/organizations/{orgId}/audit-logs")
    @Operation(summary = "Organization audit trail, newest first (admin or owner). Cursor-paginated.")
    @Transactional(readOnly = true)
    ApiResponse<List<AuditEntry>> list(AuthUser user, @PathVariable UUID orgId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit) {
        access.requireRole(orgId, user.id(), OrganizationRole.ADMIN);
        int size = Math.max(1, Math.min(limit, 100));
        List<AuditLog> rows;
        if (cursor == null || cursor.isBlank()) {
            rows = logs.firstPage(orgId, Limit.of(size + 1));
        } else {
            Cursor c = Cursor.decode(cursor);
            rows = logs.pageAfter(orgId, c.timestamp(), c.id(), Limit.of(size + 1));
        }
        boolean hasMore = rows.size() > size;
        List<AuditLog> page = hasMore ? rows.subList(0, size) : rows;
        Map<UUID, UserSummary> actors = users.getSummaries(
                page.stream().map(AuditLog::getActorUserId).filter(Objects::nonNull).distinct().toList());
        List<AuditEntry> entries = page.stream().map(a -> {
            UserSummary actor = a.getActorUserId() == null ? null : actors.get(a.getActorUserId());
            return new AuditEntry(a.getId(), a.getAction(), a.getActorUserId(),
                    actor == null ? null : actor.displayName(), a.getTargetType(), a.getTargetId(),
                    json.readTree(a.getMetadata()), a.getIpAddress(), a.getCreatedAt());
        }).toList();
        Map<String, Object> meta = new HashMap<>();
        if (hasMore) {
            AuditLog last = page.get(page.size() - 1);
            meta.put("nextCursor", new Cursor(last.getCreatedAt(), last.getId()).encode());
        }
        return ApiResponse.of(entries, meta);
    }

    record AuditEntry(UUID id, String action, UUID actorUserId, String actorName, String targetType, UUID targetId,
            JsonNode metadata, String ipAddress, Instant createdAt) {
    }
}
