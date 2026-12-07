package com.universal.messenger.user.internal;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, UUID> {

    Optional<User> findByEmail(String normalizedEmail);

    boolean existsByEmail(String normalizedEmail);

    /** Bulk update: no optimistic-lock bump, so it never conflicts with profile edits. */
    @Modifying
    @Query("update User u set u.lastSeenAt = :at where u.id = :id")
    void updateLastSeen(@Param("id") UUID id, @Param("at") Instant at);
}
