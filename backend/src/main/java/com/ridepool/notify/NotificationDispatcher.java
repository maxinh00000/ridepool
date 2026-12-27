package com.ridepool.notify;

import com.ridepool.auth.SmtpOtpSender;
import com.ridepool.notify.EmailGateway.OutgoingEmail;
import com.ridepool.notify.EmailGateway.PermanentEmailFailure;
import com.ridepool.user.AppUser;
import com.ridepool.user.UserRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends PENDING notifications (docs/DESIGN.md section 10.2).
 *
 * <p>SMTP can take seconds, so it never runs inside a database transaction. Instead a short
 * transaction <em>claims</em> due rows (SKIP LOCKED, then pushes {@code next_attempt_at} forward by
 * a lease), the emails go out with no connection held, and a second short transaction records the
 * result. If the node dies mid-send the lease runs out and another dispatcher retries the row.
 * That makes delivery at-least-once: in that rare crash window an email can arrive twice, never zero times.
 *
 * <p>Failures retry with backoff (30 s, 2 min, 10 min, 30 min) up to {@code maxAttempts}; a malformed
 * address fails at once. Rows older than {@code maxAge}, or for users who have since turned email
 * off, are closed without sending.
 */
@Component
@ConditionalOnProperty(name = "ridepool.notifications.enabled", havingValue = "true", matchIfMissing = true)
public class NotificationDispatcher {

    static final int BATCH = 20;
    static final Duration LEASE = Duration.ofMinutes(2);
    private static final Duration[] BACKOFF = {
            Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofMinutes(10), Duration.ofMinutes(30)};
    private static final Logger log = LoggerFactory.getLogger(NotificationDispatcher.class);

    private record Claimed(UUID id, int attempt, OutgoingEmail email) {}

    private final NotificationRepository notifications;
    private final UserRepository users;
    private final EmailGateway gateway;
    private final NotificationProperties props;
    private final TransactionTemplate tx;
    private final Clock clock;

    public NotificationDispatcher(NotificationRepository notifications, UserRepository users, EmailGateway gateway,
                                  NotificationProperties props, TransactionTemplate tx, Clock clock) {
        this.notifications = notifications;
        this.users = users;
        this.gateway = gateway;
        this.props = props;
        this.tx = tx;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${ridepool.notifications.dispatch-interval-ms:1000}")
    public void dispatch() {
        try {
            List<Claimed> batch;
            do {
                batch = tx.execute(status -> claimDue());
                if (batch == null) return;
                batch.forEach(this::send);
            } while (batch.size() == BATCH);
        } catch (RuntimeException e) {
            log.warn("Notification dispatch round failed, will retry: {}", e.getMessage());
        }
    }

    private List<Claimed> claimDue() {
        Instant now = clock.instant();
        List<Notification> due = notifications.lockDue(now, BATCH);
        if (due.isEmpty()) return List.of();
        Map<UUID, AppUser> byId = users.findByIdIn(due.stream().map(Notification::getUserId).distinct().toList())
                .stream().collect(Collectors.toMap(AppUser::getId, Function.identity()));

        List<Claimed> claimed = new ArrayList<>();
        for (Notification n : due) {
            AppUser u = byId.get(n.getUserId());
            if (Duration.between(n.getCreatedAt(), now).compareTo(props.maxAge()) > 0) {
                n.close(Notification.Status.EXPIRED, "not sent within " + props.maxAge());
            } else if (u == null || !u.isEmailNotifications()) {
                n.close(Notification.Status.SKIPPED, "recipient turned email notifications off");
            } else {
                n.claim(now.plus(LEASE));
                claimed.add(new Claimed(n.getId(), n.getAttempts(),
                        new OutgoingEmail(u.getEmail(), n.getSubject(), n.getBodyText(), n.getBodyHtml())));
            }
        }
        return claimed;
    }

    private void send(Claimed c) {
        String to = SmtpOtpSender.mask(c.email().to());
        try {
            gateway.send(c.email());
            record(c.id(), n -> n.sent(clock.instant()));
            log.info("Notification {} sent to {} (attempt {})", c.id(), to, c.attempt());
        } catch (PermanentEmailFailure bad) {
            record(c.id(), n -> n.fail(bad.getMessage()));
            log.error("Notification {} to {} failed permanently: {}", c.id(), to, bad.getMessage());
        } catch (RuntimeException e) {
            if (c.attempt() >= props.maxAttempts()) {
                record(c.id(), n -> n.fail(e.getMessage()));
                log.error("Notification {} to {} failed after {} attempts: {}", c.id(), to, c.attempt(), e.getMessage());
            } else {
                Duration wait = BACKOFF[Math.min(c.attempt() - 1, BACKOFF.length - 1)];
                record(c.id(), n -> n.retryAt(clock.instant().plus(wait), e.getMessage()));
                log.warn("Notification {} to {} failed (attempt {}), retrying in {}: {}", c.id(), to, c.attempt(), wait, e.getMessage());
            }
        }
    }

    private void record(UUID id, java.util.function.Consumer<Notification> change) {
        tx.executeWithoutResult(status -> notifications.findById(id).ifPresent(change));
    }
}
