package com.ridepool.chat;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface ChatMessageRepository extends JpaRepository<ChatMessage, Long> {

    /** Catch-up after reconnect. Uses ix_messages_group (group_id, id). */
    @Query("select m from ChatMessage m where m.groupId = :groupId and m.id > :afterId order by m.id asc")
    List<ChatMessage> findAfter(UUID groupId, long afterId, Pageable page);

    /** Latest page, newest first (the caller reverses it). */
    @Query("select m from ChatMessage m where m.groupId = :groupId order by m.id desc")
    List<ChatMessage> findLatest(UUID groupId, Pageable page);

    boolean existsByGroupIdAndUserId(UUID groupId, UUID userId);
}
