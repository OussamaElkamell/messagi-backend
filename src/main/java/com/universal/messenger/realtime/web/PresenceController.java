package com.universal.messenger.realtime.web;

import com.universal.messenger.organization.OrganizationAccess;
import com.universal.messenger.realtime.PresenceService;
import com.universal.messenger.shared.api.ApiResponse;
import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.shared.security.AuthUser;
import com.universal.messenger.user.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations/{orgId}/presence")
@Tag(name = "Presence")
class PresenceController {

    private static final int MAX_USERS = 200;

    private final OrganizationAccess organizations;
    private final PresenceService presence;
    private final UserService users;

    PresenceController(OrganizationAccess organizations, PresenceService presence, UserService users) {
        this.organizations = organizations;
        this.presence = presence;
        this.users = users;
    }

    @GetMapping
    @Operation(summary = "Online status and last-seen time of members of the organization")
    ApiResponse<List<PresenceView>> presence(AuthUser user, @PathVariable UUID orgId, @RequestParam List<UUID> userIds) {
        organizations.requireMember(orgId, user.id());
        if (userIds.size() > MAX_USERS) {
            throw ApiException.badRequest("too_many_users", "Ask for at most " + MAX_USERS + " users at a time");
        }
        // Only members of this organization: never reveal presence of outsiders.
        Set<UUID> members = organizations.memberUserIds(orgId, userIds);
        Set<UUID> online = presence.onlineAmong(members);
        Map<UUID, Instant> lastSeen = users.getLastSeen(members);
        return ApiResponse.of(members.stream()
                .map(id -> new PresenceView(id, online.contains(id), lastSeen.get(id)))
                .toList());
    }

    record PresenceView(UUID userId, boolean online, Instant lastSeenAt) {
    }
}
