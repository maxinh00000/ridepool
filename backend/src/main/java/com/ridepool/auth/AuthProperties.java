package com.ridepool.auth;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Sign-in settings (prefix {@code ridepool.auth}).
 *
 * @param jwtSecret          base64 HMAC key, at least 32 bytes. Required; no default outside dev.
 * @param otpPepper          server-side secret mixed into OTP hashes, so a DB leak does not reveal codes
 * @param accessTokenTtl     lifetime of a JWT access token
 * @param refreshTokenTtl    lifetime of a refresh token
 * @param otpTtl             how long a one-time code stays valid
 * @param otpMaxAttempts     wrong guesses allowed per code
 * @param otpResendCooldown  minimum gap between two codes to the same email
 * @param otpMaxSendsPerHour codes per email per hour
 */
@ConfigurationProperties("ridepool.auth")
public record AuthProperties(
        String jwtSecret,
        String otpPepper,
        Duration accessTokenTtl,
        Duration refreshTokenTtl,
        Duration otpTtl,
        int otpMaxAttempts,
        Duration otpResendCooldown,
        int otpMaxSendsPerHour) {

    public AuthProperties {
        if (accessTokenTtl == null) accessTokenTtl = Duration.ofMinutes(15);
        if (refreshTokenTtl == null) refreshTokenTtl = Duration.ofDays(30);
        if (otpTtl == null) otpTtl = Duration.ofMinutes(10);
        if (otpMaxAttempts <= 0) otpMaxAttempts = 5;
        if (otpResendCooldown == null) otpResendCooldown = Duration.ofSeconds(60);
        if (otpMaxSendsPerHour <= 0) otpMaxSendsPerHour = 5;
    }
}
