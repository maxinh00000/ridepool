package com.ridepool.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How one-time codes are delivered (prefix {@code ridepool.otp}).
 *
 * @param sender      {@code smtp} (email; the default) or {@code log} (dev only: print to the log)
 * @param from        sender address, e.g. {@code RidePool <no-reply@yourdomain>}; required for smtp
 * @param logCodes    dev only: also print each code to the log, so sign-in works without opening a mailbox
 * @param maxAttempts SMTP attempts per code before giving up (transient failures only)
 */
@ConfigurationProperties("ridepool.otp")
public record OtpProperties(String sender, String from, boolean logCodes, int maxAttempts) {

    public OtpProperties {
        if (sender == null || sender.isBlank()) sender = "smtp";
        if (maxAttempts <= 0) maxAttempts = 3;
    }
}
