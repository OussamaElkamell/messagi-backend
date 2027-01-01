package com.universal.messenger.conversation.internal;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GroupCallMemberRepository extends JpaRepository<GroupCallMember, UUID> {

    List<GroupCallMember> findByCallId(UUID callId);

    List<GroupCallMember> findByCallIdIn(Collection<UUID> callIds);

    Optional<GroupCallMember> findByCallIdAndUserId(UUID callId, UUID userId);
}
