package com.ridepool.auth;

import com.ridepool.tenant.TenantService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Email one-time codes (docs/DESIGN.md section 13): 6 digits, short expiry, limited wrong guesses,
 * a resend cooldown and an hourly send cap per email. Codes are stored as HMAC hashes with a pepper.
 */
@Service
public class OtpService {

    private static final Pattern EMAIL = Pattern.compile("[^@\\s]{1,64}@[a-z0-9.-]{3,253}");

    public record Verified(String email, UUID tenantId) {}

    /** Thrown when a limit is hit; mapped to HTTP 429. */
    public static class TooManyRequestsException extends RuntimeException {
        public TooManyRequestsException(String message) { super(message); }
    }

    /** Thrown for a wrong, expired or exhausted code; mapped to HTTP 401. */
    public static class InvalidCodeException extends RuntimeException {
        public InvalidCodeException(String message) { super(message); }
    }

    private final OtpCodeRepository codes;
    private final OtpSender sender;
    private final TenantService tenants;
    private final AuthProperties props;
    private final Clock clock;

    public OtpService(OtpCodeRepository codes, OtpSender sender, TenantService tenants, AuthProperties props, Clock clock) {
        this.codes = codes;
        this.sender = sender;
        this.tenants = tenants;
        this.props = props;
        this.clock = clock;
    }

    public static String normalize(String email) {
        String e = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        if (!EMAIL.matcher(e).matches()) throw new IllegalArgumentException("Invalid email address");
        return e;
    }

    @Transactional
    public void request(String rawEmail) {
        String email = normalize(rawEmail);
        if (tenants.tenantForEmail(email).isEmpty()) {
            throw new IllegalArgumentException("Your organization is not on RidePool yet");
        }
        Instant now = clock.instant();
        String code = Crypto.sixDigitCode();
        String hash = hash(email, code);

        OtpCode existing = codes.findForUpdate(email).orElse(null);
        if (existing == null) {
            codes.save(new OtpCode(email, hash, now, props.otpTtl()));
        } else {
            Duration sinceLast = Duration.between(existing.getLastSentAt(), now);
            if (sinceLast.compareTo(props.otpResendCooldown()) < 0) {
                throw new TooManyRequestsException("Please wait before requesting another code");
            }
            if (existing.sendsInWindowAt(now) >= props.otpMaxSendsPerHour()) {
                throw new TooManyRequestsException("Too many codes requested; try again later");
            }
            existing.reissue(hash, now, props.otpTtl());
        }
        sendAfterCommit(email, code);
    }

    /**
     * Deliver only once the code is durably stored. Sending earlier could email a code whose
     * transaction then rolls back (e.g. two parallel requests racing on the same email), and that
     * code would never work.
     */
    private void sendAfterCommit(String email, String code) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            sender.send(email, code);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                sender.send(email, code);
            }
        });
    }

    /**
     * Checks a code. A wrong guess is counted and committed even though an exception is thrown
     * (noRollbackFor), otherwise an attacker could guess without limit.
     */
    @Transactional(noRollbackFor = InvalidCodeException.class)
    public Verified verify(String rawEmail, String code) {
        String email = normalize(rawEmail);
        OtpCode otp = codes.findForUpdate(email).orElseThrow(() -> new InvalidCodeException("Invalid or expired code"));
        Instant now = clock.instant();

        if (now.isAfter(otp.getExpiresAt()) || otp.getAttempts() >= props.otpMaxAttempts()) {
            throw new InvalidCodeException("Invalid or expired code");
        }
        if (code == null || !Crypto.constantTimeEquals(otp.getCodeHash(), hash(email, code.trim()))) {
            otp.recordFailedAttempt();
            throw new InvalidCodeException("Invalid or expired code");
        }
        codes.delete(otp); // single use
        UUID tenantId = tenants.tenantForEmail(email)
                .orElseThrow(() -> new InvalidCodeException("Your organization is not on RidePool"));
        return new Verified(email, tenantId);
    }

    private String hash(String email, String code) {
        return Crypto.hmacSha256Hex(props.otpPepper(), email + ":" + code);
    }
}
