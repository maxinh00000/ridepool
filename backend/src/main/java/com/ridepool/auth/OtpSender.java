package com.ridepool.auth;

/** Delivers a one-time code. Dev logs it; production plugs in email (SMTP / a provider) later. */
public interface OtpSender {

    void send(String email, String code);
}
