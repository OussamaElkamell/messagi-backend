package com.universal.messenger.auth.internal;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserTokenRepository extends JpaRepository<UserToken, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from UserToken t where t.tokenHash = :hash and t.purpose = :purpose")
    Optional<UserToken> findForUpdate(@Param("hash") String hash, @Param("purpose") UserToken.Purpose purpose);

    /** Invalidates earlier links of the same kind so only the newest one works. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update UserToken t set t.usedAt = :now
            where t.userId = :userId and t.purpose = :purpose and t.usedAt is null
            """)
    int invalidateOpen(@Param("userId") UUID userId, @Param("purpose") UserToken.Purpose purpose,
            @Param("now") Instant now);
}
