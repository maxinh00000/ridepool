package com.ridepool.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * DEV ONLY ({@code ridepool.otp.sender=log}): prints the code to the log instead of emailing it.
 * Refuses to start outside the dev profile, so a misconfigured production can never write
 * working sign-in codes into its logs.
 */
@Component
@ConditionalOnProperty(name = "ridepool.otp.sender", havingValue = "log")
public class LoggingOtpSender implements OtpSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingOtpSender.class);

    public LoggingOtpSender(Environment env) {
        if (!env.matchesProfiles("dev")) {
            throw new IllegalStateException("ridepool.otp.sender=log is dev-only; use smtp in other environments");
        }
    }

    @Override
    public void send(String email, String code) {
        log.warn("[DEV] One-time code for {} is {}", email, code);
    }
}
