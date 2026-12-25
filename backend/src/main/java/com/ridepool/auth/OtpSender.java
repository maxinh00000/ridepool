package com.ridepool.auth;

/**
 * Delivers a one-time code. Called after the code's transaction commits, so a rolled-back request
 * never emails a code that cannot work. Implementations: {@link SmtpOtpSender} (default) and
 * {@link LoggingOtpSender} (dev only); tests plug in a capturing one.
 */
public interface OtpSender {

    void send(String email, String code);
}
