package com.ridepool.common;

import java.time.Duration;

/** A rate limit refused the call; mapped to HTTP 429 with a Retry-After header. */
public class RateLimitedException extends RuntimeException {

    private final Duration retryAfter;

    public RateLimitedException(String message, Duration retryAfter) {
        super(message);
        this.retryAfter = retryAfter;
    }

    public Duration retryAfter() {
        return retryAfter;
    }

    /** Whole seconds, rounded up and at least 1: what Retry-After carries. */
    public static long seconds(Duration d) {
        long ms = d == null ? 0 : d.toMillis();
        return Math.max(1, (ms + 999) / 1000);
    }

    /** "in 40 seconds", "in 3 minutes": for messages people read. */
    public static String in(Duration d) {
        long s = seconds(d);
        if (s < 90) return "in " + s + (s == 1 ? " second" : " seconds");
        long m = (s + 59) / 60;
        if (m < 90) return "in " + m + " minutes";
        return "in " + ((m + 59) / 60) + " hours";
    }
}
