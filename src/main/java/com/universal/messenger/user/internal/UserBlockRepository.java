package com.universal.messenger.user.internal;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserBlockRepository extends JpaRepository<UserBlock, UserBlock.Key> {

    List<UserBlock> findByIdBlockerIdOrderByCreatedAtDesc(UUID blockerId);

    /** Blocks in either direction between {@code userId} and any of {@code others}. */
    @Query("""
            select b from UserBlock b
            where (b.id.blockerId = :userId and b.id.blockedId in :others)
               or (b.id.blockedId = :userId and b.id.blockerId in :others)
            """)
    List<UserBlock> findBetween(@Param("userId") UUID userId, @Param("others") Collection<UUID> others);
}
