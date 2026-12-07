package com.universal.messenger.user;

import com.universal.messenger.shared.error.ApiException;
import com.universal.messenger.user.internal.User;
import com.universal.messenger.user.internal.UserBlock;
import com.universal.messenger.user.internal.UserBlockRepository;
import com.universal.messenger.user.internal.UserRepository;
import com.universal.messenger.user.internal.UserStatus;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Public API of the user module. Password hashes never leave this module.
 */
@Service
public class UserService {

    private final UserRepository users;
    private final UserBlockRepository blocks;
    private final PasswordEncoder passwordEncoder;
    private final String timingDummyHash;

    public UserService(UserRepository users, UserBlockRepository blocks, PasswordEncoder passwordEncoder) {
        this.users = users;
        this.blocks = blocks;
        this.passwordEncoder = passwordEncoder;
        this.timingDummyHash = passwordEncoder.encode("timing-equalizer-not-a-real-password");
    }

    @Transactional
    public UserAccount register(String email, String rawPassword, String displayName) {
        String normalized = User.normalizeEmail(email);
        if (users.existsByEmail(normalized)) {
            throw ApiException.conflict("email_taken", "An account with this email already exists");
        }
        User user = users.save(new User(normalized, passwordEncoder.encode(rawPassword), displayName));
        return toAccount(user);
    }

    /**
     * Checks credentials. Runs a hash comparison even for unknown emails so response time
     * does not reveal whether an account exists.
     */
    @Transactional(readOnly = true)
    public Optional<UserAccount> authenticate(String email, String rawPassword) {
        Optional<User> user = users.findByEmail(User.normalizeEmail(email));
        if (user.isEmpty()) {
            passwordEncoder.matches(rawPassword, timingDummyHash);
            return Optional.empty();
        }
        return passwordEncoder.matches(rawPassword, user.get().getPasswordHash())
                ? user.map(UserService::toAccount)
                : Optional.empty();
    }

    @Transactional(readOnly = true)
    public boolean passwordMatches(UUID userId, String rawPassword) {
        return passwordEncoder.matches(rawPassword, load(userId).getPasswordHash());
    }

    @Transactional(readOnly = true)
    public UserAccount getAccount(UUID userId) {
        return toAccount(load(userId));
    }

    @Transactional(readOnly = true)
    public Optional<UserAccount> findByEmail(String email) {
        return users.findByEmail(User.normalizeEmail(email)).map(UserService::toAccount);
    }

    @Transactional(readOnly = true)
    public Map<UUID, UserSummary> getSummaries(Collection<UUID> ids) {
        return users.findAllById(ids).stream()
                .map(u -> new UserSummary(u.getId(), u.getDisplayName(), u.getEmail(), u.getAvatarUrl()))
                .collect(Collectors.toMap(UserSummary::id, Function.identity()));
    }

    @Transactional
    public void markEmailVerified(UUID userId) {
        load(userId).markEmailVerified(Instant.now());
    }

    @Transactional
    public void changePassword(UUID userId, String rawPassword) {
        load(userId).changePasswordHash(passwordEncoder.encode(rawPassword));
    }

    @Transactional
    public UserAccount updateProfile(UUID userId, String displayName, String avatarUrl) {
        User user = load(userId);
        user.updateProfile(displayName, avatarUrl);
        return toAccount(user);
    }

    /** Last time each user was connected; absent for users never seen online. */
    @Transactional(readOnly = true)
    public Map<UUID, Instant> getLastSeen(Collection<UUID> ids) {
        Map<UUID, Instant> result = new HashMap<>();
        users.findAllById(ids).forEach(u -> {
            if (u.getLastSeenAt() != null) {
                result.put(u.getId(), u.getLastSeenAt());
            }
        });
        return result;
    }

    @Transactional
    public void touchLastSeen(UUID userId, Instant at) {
        users.updateLastSeen(userId, at);
    }

    @Transactional
    public void block(UUID blockerId, UUID blockedId) {
        if (blockerId.equals(blockedId)) {
            throw ApiException.badRequest("cannot_block_self", "You cannot block yourself");
        }
        load(blockedId);
        UserBlock.Key key = new UserBlock.Key(blockerId, blockedId);
        if (!blocks.existsById(key)) {
            blocks.save(new UserBlock(blockerId, blockedId, Instant.now()));
        }
    }

    @Transactional
    public void unblock(UUID blockerId, UUID blockedId) {
        blocks.deleteById(new UserBlock.Key(blockerId, blockedId));
    }

    @Transactional(readOnly = true)
    public List<BlockedUser> listBlocked(UUID blockerId) {
        List<UserBlock> list = blocks.findByIdBlockerIdOrderByCreatedAtDesc(blockerId);
        Map<UUID, UserSummary> profiles = getSummaries(list.stream().map(b -> b.getId().blockedId()).toList());
        return list.stream()
                .filter(b -> profiles.containsKey(b.getId().blockedId()))
                .map(b -> new BlockedUser(profiles.get(b.getId().blockedId()), b.getCreatedAt()))
                .toList();
    }

    /** Block status between {@code viewerId} and each of {@code others}, from the viewer's side. */
    @Transactional(readOnly = true)
    public Map<UUID, BlockStatus> blockStatuses(UUID viewerId, Collection<UUID> others) {
        Map<UUID, BlockStatus> result = new HashMap<>();
        if (others.isEmpty()) {
            return result;
        }
        for (UserBlock b : blocks.findBetween(viewerId, others)) {
            boolean byMe = b.getId().blockerId().equals(viewerId);
            UUID other = byMe ? b.getId().blockedId() : b.getId().blockerId();
            BlockStatus current = result.getOrDefault(other, BlockStatus.NONE);
            result.put(other, byMe ? new BlockStatus(true, current.blockedMe()) : new BlockStatus(current.blockedByMe(), true));
        }
        return result;
    }

    public record BlockedUser(UserSummary user, Instant blockedAt) {
    }

    private User load(UUID userId) {
        return users.findById(userId)
                .orElseThrow(() -> ApiException.notFound("user_not_found", "User not found"));
    }

    private static UserAccount toAccount(User u) {
        return new UserAccount(u.getId(), u.getEmail(), u.getDisplayName(), u.getAvatarUrl(),
                u.getEmailVerifiedAt() != null, u.getStatus() == UserStatus.ACTIVE, u.getCreatedAt());
    }
}
