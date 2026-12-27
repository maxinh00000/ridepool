package com.ridepool.ratelimit;

import com.ridepool.ratelimit.RateLimitProperties.Policy;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Distributed token buckets in Redis (docs/DESIGN.md section 13.1).
 *
 * <p>One request may draw on several buckets (per user, per tenant, per endpoint). They are checked
 * and charged in one Lua script: one round trip, and atomic, so two app nodes serving the same user
 * at the same moment cannot both spend the last token.
 *
 * <p><b>Fails open:</b> if Redis is unreachable the request is allowed and a warning is logged (at
 * most once a minute). An outage of the limiter should not take the whole API down with it; the
 * limits that matter most for safety (sign-in codes per email, wrong guesses per code) are enforced
 * in Postgres by OtpService and do not depend on Redis.
 */
@Component
public class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);
    static final String KEY_PREFIX = "rl:";

    /** One bucket to draw from: a policy and whose bucket it is (an address, a user id, a tenant id). */
    public record Bucket(String policy, String subject) {}

    /**
     * The outcome. On a refusal {@code retryAfter} is when the emptiest bucket has a token again;
     * {@code limit}/{@code remaining} describe the bucket closest to empty, for RateLimit-* headers.
     */
    public record Decision(boolean allowed, Duration retryAfter, String policy, int limit, long remaining) {
        static Decision unlimited() {
            return new Decision(true, Duration.ZERO, null, 0, 0);
        }
    }

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> SCRIPT =
            RedisScript.of(new ClassPathResource("ratelimit/token_bucket.lua"), List.class);

    private final StringRedisTemplate redis;
    private final RateLimitProperties props;
    private final MeterRegistry meters;
    private final AtomicLong lastFailureLog = new AtomicLong();

    public RateLimiter(StringRedisTemplate redis, RateLimitProperties props, MeterRegistry meters) {
        this.redis = redis;
        this.props = props;
        this.meters = meters;
    }

    public boolean enabled() {
        return props.enabled();
    }

    public Decision tryAcquire(Bucket... buckets) {
        return tryAcquire(List.of(buckets));
    }

    public Decision tryAcquire(List<Bucket> buckets) {
        if (!props.enabled() || buckets.isEmpty()) return Decision.unlimited();

        List<String> keys = new ArrayList<>(buckets.size());
        List<String> args = new ArrayList<>(buckets.size() * 2);
        List<Policy> policies = new ArrayList<>(buckets.size());
        for (Bucket b : buckets) {
            Policy p = props.policy(b.policy());
            policies.add(p);
            keys.add(KEY_PREFIX + b.policy() + ":" + b.subject());
            args.add(Integer.toString(p.capacity()));
            args.add(Long.toString(p.refillEvery().toMillis()));
        }

        List<?> result;
        try {
            result = redis.execute(SCRIPT, keys, args.toArray());
        } catch (RuntimeException e) {
            failedOpen(e);
            return Decision.unlimited();
        }
        if (result == null || result.size() != 2 + buckets.size()) {
            failedOpen(new IllegalStateException("unexpected script result " + result));
            return Decision.unlimited();
        }

        boolean allowed = number(result.get(0)) == 1;
        Duration retryAfter = Duration.ofMillis(number(result.get(1)));

        // Report the bucket with the fewest tokens left relative to its size.
        int tightest = 0;
        for (int i = 1; i < buckets.size(); i++) {
            if (fill(result, policies, i) < fill(result, policies, tightest)) tightest = i;
        }
        long remaining = Math.max(0, number(result.get(2 + tightest)));
        Decision d = new Decision(allowed, retryAfter, buckets.get(tightest).policy(),
                policies.get(tightest).capacity(), remaining);

        if (!allowed) {
            // Name the bucket that actually refused, not just the tightest one.
            for (int i = 0; i < buckets.size(); i++) {
                if (number(result.get(2 + i)) < 1) {
                    meters.counter("ridepool.ratelimit.refused", "policy", buckets.get(i).policy()).increment();
                }
            }
        }
        return d;
    }

    private static double fill(List<?> result, List<Policy> policies, int i) {
        return (double) number(result.get(2 + i)) / policies.get(i).capacity();
    }

    private static long number(Object o) {
        return ((Number) o).longValue();
    }

    private void failedOpen(RuntimeException e) {
        meters.counter("ridepool.ratelimit.errors").increment();
        long now = System.currentTimeMillis();
        long last = lastFailureLog.get();
        if (now - last > 60_000 && lastFailureLog.compareAndSet(last, now)) {
            log.warn("Rate limiter unavailable, allowing requests: {}", e.toString());
        }
    }
}
