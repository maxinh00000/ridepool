package com.ridepool.ratelimit;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Rate limits (prefix {@code ridepool.rate-limit}). Each policy is a token bucket: it holds up to
 * {@code capacity} tokens (the burst), every request takes one, and one comes back every
 * {@code refillEvery}. Sustained rate = one request per refillEvery.
 *
 * <p>Configuration only overrides the numbers; which requests use which policy is fixed in
 * {@link RateLimitFilter}. Every policy has a default here, so a missing entry never disables it.
 *
 * @param enabled  off in tests that sign many users in from one address
 * @param policies overrides by name, e.g. {@code otp-ip: {capacity: 30, refill-every: 30s}}
 */
@ConfigurationProperties("ridepool.rate-limit")
public record RateLimitProperties(Boolean enabled, Map<String, Policy> policies) {

    public record Policy(int capacity, Duration refillEvery) {
        public Policy {
            if (capacity < 1) throw new IllegalArgumentException("rate-limit capacity must be >= 1");
            if (refillEvery == null || refillEvery.toMillis() < 1) {
                throw new IllegalArgumentException("rate-limit refill-every must be >= 1ms");
            }
        }
    }

    /** Sign-in codes per client address. Generous because a whole campus can share one NAT address. */
    public static final String OTP_IP = "otp-ip";
    /** Every unauthenticated call (/auth, /admin) per client address. */
    public static final String AUTH_IP = "auth-ip";
    /** Every authenticated call per user: reads and writes. */
    public static final String API_USER = "api-user";
    /** Writes (POST/PUT/PATCH/DELETE) per user, chat excepted. */
    public static final String WRITE_USER = "write-user";
    /** New trip requests per user: each one costs matching work. */
    public static final String TRIP_CREATE = "trip-create";
    /** Chat messages per user, over REST and WebSocket. */
    public static final String CHAT_USER = "chat-user";
    /** All authenticated calls of one organization together: one tenant cannot starve the others. */
    public static final String TENANT = "tenant";

    static final Map<String, Policy> DEFAULTS = Map.of(
            OTP_IP, new Policy(60, Duration.ofSeconds(10)),          // 360 an hour
            AUTH_IP, new Policy(300, Duration.ofMillis(200)),        // 5 a second
            API_USER, new Policy(120, Duration.ofMillis(500)),       // 2 a second
            WRITE_USER, new Policy(30, Duration.ofSeconds(2)),       // 30 a minute
            TRIP_CREATE, new Policy(10, Duration.ofMinutes(3)),      // 20 an hour
            CHAT_USER, new Policy(20, Duration.ofSeconds(1)),        // 1 a second
            TENANT, new Policy(2000, Duration.ofMillis(10)));        // 100 a second

    public RateLimitProperties {
        if (enabled == null) enabled = true;
        Map<String, Policy> merged = new LinkedHashMap<>(DEFAULTS);
        if (policies != null) {
            policies.forEach((name, p) -> {
                if (!DEFAULTS.containsKey(name)) {
                    throw new IllegalArgumentException("Unknown rate-limit policy '" + name + "', known: " + DEFAULTS.keySet());
                }
                merged.put(name, p);
            });
        }
        policies = Map.copyOf(merged);
    }

    public Policy policy(String name) {
        Policy p = policies.get(name);
        if (p == null) throw new IllegalArgumentException("Unknown rate-limit policy " + name);
        return p;
    }
}
