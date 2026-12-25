package com.ridepool.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;

/** The current one-time code for an email address, plus its rate-limit counters. */
@Entity
@Table(name = "otp_codes")
public class OtpCode {

    @Id
    private String email;

    @Column(name = "code_hash", nullable = false)
    private String codeHash;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "last_sent_at", nullable = false)
    private Instant lastSentAt;

    @Column(name = "window_started_at", nullable = false)
    private Instant windowStartedAt;

    @Column(name = "sends_in_window", nullable = false)
    private int sendsInWindow;

    protected OtpCode() {}

    public OtpCode(String email, String codeHash, Instant now, Duration ttl) {
        this.email = email;
        this.windowStartedAt = now;
        this.sendsInWindow = 0;
        reissue(codeHash, now, ttl);
    }

    /** Replace the code; counts toward the hourly send limit and resets wrong-guess attempts. */
    public void reissue(String codeHash, Instant now, Duration ttl) {
        if (Duration.between(windowStartedAt, now).compareTo(Duration.ofHours(1)) >= 0) {
            windowStartedAt = now;
            sendsInWindow = 0;
        }
        this.codeHash = codeHash;
        this.expiresAt = now.plus(ttl);
        this.attempts = 0;
        this.lastSentAt = now;
        this.sendsInWindow++;
    }

    public void recordFailedAttempt() {
        attempts++;
    }

    /** Sends made in the current hour, or 0 if the hour has already rolled over at {@code now}. */
    public int sendsInWindowAt(Instant now) {
        return Duration.between(windowStartedAt, now).compareTo(Duration.ofHours(1)) >= 0 ? 0 : sendsInWindow;
    }

    public String getEmail() { return email; }
    public String getCodeHash() { return codeHash; }
    public Instant getExpiresAt() { return expiresAt; }
    public int getAttempts() { return attempts; }
    public Instant getLastSentAt() { return lastSentAt; }
}
