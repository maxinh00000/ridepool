package com.ridepool.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** DEV ONLY: prints the code to the application log instead of emailing it. */
@Component
@Profile("dev")
public class LoggingOtpSender implements OtpSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingOtpSender.class);

    @Override
    public void send(String email, String code) {
        log.warn("[DEV] One-time code for {} is {}", email, code);
    }
}
