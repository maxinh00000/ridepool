package com.ridepool.auth;

import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.time.Duration;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * Emails one-time codes over SMTP. Works with any SMTP service; free tiers that fit a pilot:
 * Brevo (300/day), Gmail with an app password (about 500/day), Resend (3,000/month).
 *
 * <ul>
 *   <li><b>Off the request thread.</b> OtpService calls this after its transaction commits; the
 *       actual SMTP conversation (often 0.5-2 s) runs on a small dedicated pool, so sign-in
 *       requests stay fast and a slow mail server cannot exhaust web threads.</li>
 *   <li><b>Retries</b> transient failures (connection, timeouts, 4xx) with backoff. Bad credentials
 *       or a malformed address fail at once: retrying will not help.</li>
 *   <li><b>Bounded queue.</b> If the mail server is down and the queue fills, new codes are dropped
 *       with an error log rather than piling up in memory; the user can resend after the cooldown.</li>
 *   <li><b>No codes in logs</b> outside dev, and recipient addresses are masked.</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(name = "ridepool.otp.sender", havingValue = "smtp", matchIfMissing = true)
public class SmtpOtpSender implements OtpSender, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(SmtpOtpSender.class);
    private static final long[] BACKOFF_MS = {1_000, 4_000, 10_000};

    private final JavaMailSender mail;
    private final InternetAddress from;
    private final Duration codeTtl;
    private final OtpProperties props;
    private final ThreadPoolTaskExecutor pool;

    public SmtpOtpSender(ObjectProvider<JavaMailSender> mail, OtpProperties props, AuthProperties auth, Environment env) {
        String host = env.getProperty("spring.mail.host", "");
        JavaMailSender sender = mail.getIfAvailable();
        if (host.isBlank() || sender == null) {
            throw new IllegalStateException("Email sign-in codes need an SMTP server: set MAIL_HOST (and MAIL_PORT, "
                    + "MAIL_USERNAME, MAIL_PASSWORD), or run with the dev profile. See README, section Email.");
        }
        if (props.from() == null || props.from().isBlank()) {
            throw new IllegalStateException("Set MAIL_FROM (ridepool.otp.from), e.g. \"RidePool <no-reply@yourdomain>\"");
        }
        if (props.logCodes() && !env.matchesProfiles("dev")) {
            throw new IllegalStateException("ridepool.otp.log-codes is dev-only: it would write sign-in codes to production logs");
        }
        try {
            this.from = InternetAddress.parse(props.from(), true)[0];
        } catch (Exception e) {
            throw new IllegalStateException("MAIL_FROM is not a valid address: " + props.from(), e);
        }
        this.mail = sender;
        this.codeTtl = auth.otpTtl();
        this.props = props;
        this.pool = new ThreadPoolTaskExecutor();
        pool.setThreadNamePrefix("otp-mail-");
        pool.setCorePoolSize(2);
        pool.setMaxPoolSize(2);
        pool.setQueueCapacity(500);
        pool.setWaitForTasksToCompleteOnShutdown(true);
        pool.setAwaitTerminationSeconds(15);
        pool.initialize();
    }

    @Override
    public void send(String email, String code) {
        if (props.logCodes()) {
            log.warn("[DEV] One-time code for {} is {}", email, code);
        }
        try {
            pool.execute(() -> deliver(email, code));
        } catch (RejectedExecutionException full) {
            log.error("Sign-in email queue is full; dropped code for {}", mask(email));
        }
    }

    void deliver(String email, String code) {
        OtpEmail content = OtpEmail.of(code, codeTtl);
        for (int attempt = 1; ; attempt++) {
            try {
                MimeMessage message = mail.createMimeMessage();
                MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
                helper.setFrom(from);
                helper.setTo(email);
                helper.setSubject(content.subject());
                helper.setText(content.text(), content.html());
                message.setHeader("Auto-Submitted", "auto-generated"); // RFC 3834: no auto-replies, please
                mail.send(message);
                log.info("Sign-in email sent to {} (attempt {})", mask(email), attempt);
                return;
            } catch (MailAuthenticationException | MailParseException | MailPreparationException permanent) {
                log.error("Sign-in email to {} failed permanently: {}", mask(email), permanent.getMessage());
                return;
            } catch (MailException | jakarta.mail.MessagingException e) {
                if (attempt >= props.maxAttempts()) {
                    log.error("Sign-in email to {} failed after {} attempts: {}", mask(email), attempt, e.getMessage());
                    return;
                }
                log.warn("Sign-in email to {} failed (attempt {}), retrying: {}", mask(email), attempt, e.getMessage());
                try {
                    Thread.sleep(BACKOFF_MS[Math.min(attempt - 1, BACKOFF_MS.length - 1)]);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** "asha@demo.edu" -> "a***@demo.edu": enough to debug delivery, not a list of users. */
    public static String mask(String email) {
        int at = email.indexOf('@');
        if (at <= 0) return "***";
        return email.charAt(0) + "***" + email.substring(at);
    }

    @Override
    public void destroy() {
        pool.shutdown();
    }
}
