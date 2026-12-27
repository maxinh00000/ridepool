package com.ridepool.safety;

import com.ridepool.auth.AuthProperties;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Makes a suspension take effect at once, despite stateless JWTs (docs/DESIGN.md section 13.2).
 *
 * <p>Suspending revokes the refresh tokens, but an access token already issued stays valid for up
 * to its 15-minute life. So suspension also writes {@code rp:suspended:<userId>} to Redis, and
 * SuspensionFilter refuses any request whose user has the key. The key only has to outlive the
 * longest access token still in circulation: after that the token has expired and cannot be
 * refreshed, so the key expires by itself and the deny list never grows.
 *
 * <p>Fails open like the rate limiter: if Redis is down, the gap is back to at most 15 minutes,
 * and sign-in and refresh are still refused by Postgres.
 */
@Component
public class SuspensionMarker {

    private static final Logger log = LoggerFactory.getLogger(SuspensionMarker.class);
    static final String KEY_PREFIX = "rp:suspended:";

    private final StringRedisTemplate redis;
    private final Duration ttl;
    private final AtomicLong lastFailureLog = new AtomicLong();

    public SuspensionMarker(StringRedisTemplate redis, AuthProperties auth) {
        this.redis = redis;
        this.ttl = auth.accessTokenTtl().plusMinutes(1);   // + clock skew between nodes
    }

    public boolean isSuspended(UUID userId) {
        try {
            return Boolean.TRUE.equals(redis.hasKey(KEY_PREFIX + userId));
        } catch (RuntimeException e) {
            failedOpen(e);
            return false;
        }
    }

    /** After the suspension commits: a rollback must not leave a marker behind. */
    void markAfterCommit(UUID userId) {
        afterCommit(() -> redis.opsForValue().set(KEY_PREFIX + userId, "1", ttl));
    }

    void clearAfterCommit(UUID userId) {
        afterCommit(() -> redis.delete(KEY_PREFIX + userId));
    }

    private void afterCommit(Runnable action) {
        Runnable safe = () -> {
            try {
                action.run();
            } catch (RuntimeException e) {
                failedOpen(e);
            }
        };
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            safe.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                safe.run();
            }
        });
    }

    private void failedOpen(RuntimeException e) {
        long now = System.currentTimeMillis();
        long last = lastFailureLog.get();
        if (now - last > 60_000 && lastFailureLog.compareAndSet(last, now)) {
            log.warn("Suspension marker unavailable in Redis: {}", e.toString());
        }
    }
}
