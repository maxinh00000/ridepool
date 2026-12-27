package com.ridepool.notify;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface NotificationRepository extends JpaRepository<Notification, UUID> {

    /**
     * Inserts unless this user already has a notification for this event (a redelivered event).
     * Returns 1 if inserted, 0 if it was a duplicate. ON CONFLICT rather than check-then-insert, so
     * two nodes handling the same event at once cannot both insert.
     */
    @Modifying
    @Query(value = """
            INSERT INTO notifications (id, tenant_id, user_id, event_id, kind, group_id, subject, body_text, body_html)
            VALUES (:id, :tenantId, :userId, :eventId, :kind, :groupId, :subject, :bodyText, :bodyHtml)
            ON CONFLICT (event_id, user_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(UUID id, UUID tenantId, UUID userId, UUID eventId, String kind, UUID groupId,
                       String subject, String bodyText, String bodyHtml);

    /** Due rows, oldest first, locked with SKIP LOCKED so several dispatchers never take the same row. Uses ix_notifications_due. */
    @Query(value = """
            SELECT * FROM notifications
            WHERE status = 'PENDING' AND next_attempt_at <= :now
            ORDER BY next_attempt_at
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<Notification> lockDue(Instant now, int limit);

    List<Notification> findByUserIdOrderByCreatedAtDesc(UUID userId);

    List<Notification> findByEventId(UUID eventId);
}
