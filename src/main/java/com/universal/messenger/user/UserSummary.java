package com.universal.messenger.user;

import java.util.UUID;

/** Public profile fields of a user, safe to show to people in the same organization. */
public record UserSummary(UUID id, String displayName, String email, String avatarUrl) {
}
