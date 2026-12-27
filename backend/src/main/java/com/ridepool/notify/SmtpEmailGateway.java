package com.ridepool.notify;

import com.ridepool.auth.OtpProperties;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.env.Environment;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

/**
 * Sends notification emails through the same SMTP server and From address as sign-in codes.
 * Unlike sign-in codes there is no in-memory queue here: the notifications table is the queue,
 * so a mail outage only delays emails, it never loses them.
 */
@Component
@ConditionalOnExpression("${ridepool.notifications.enabled:true} and '${ridepool.notifications.sender:smtp}' == 'smtp'")
public class SmtpEmailGateway implements EmailGateway {

    private final JavaMailSender mail;
    private final InternetAddress from;

    public SmtpEmailGateway(ObjectProvider<JavaMailSender> mail, OtpProperties otp, Environment env) {
        JavaMailSender sender = mail.getIfAvailable();
        if (env.getProperty("spring.mail.host", "").isBlank() || sender == null) {
            throw new IllegalStateException("Email notifications need an SMTP server: set MAIL_HOST (see README, "
                    + "section Email), or set ridepool.notifications.enabled=false");
        }
        try {
            this.from = InternetAddress.parse(otp.from(), true)[0];
        } catch (Exception e) {
            throw new IllegalStateException("MAIL_FROM is not a valid address: " + otp.from(), e);
        }
        this.mail = sender;
    }

    @Override
    public void send(OutgoingEmail email) {
        try {
            MimeMessage message = mail.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(from);
            helper.setTo(email.to());
            helper.setSubject(email.subject());
            helper.setText(email.text(), email.html());
            message.setHeader("Auto-Submitted", "auto-generated");   // RFC 3834: no auto-replies, please
            mail.send(message);
        } catch (MailParseException | MailPreparationException | jakarta.mail.internet.AddressException bad) {
            throw new PermanentEmailFailure(bad.getMessage(), bad);
        } catch (jakarta.mail.MessagingException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }
}
