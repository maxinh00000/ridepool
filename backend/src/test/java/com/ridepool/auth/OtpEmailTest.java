package com.ridepool.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mock.env.MockEnvironment;

class OtpEmailTest {

    private static final AuthProperties AUTH = new AuthProperties("x", "y", null, null, Duration.ofMinutes(10), 0, null, 0);

    @Test
    void emailCarriesTheCodeInSubjectTextAndHtmlWithTheExpiry() {
        OtpEmail mail = OtpEmail.of("042917", Duration.ofMinutes(10));
        assertThat(mail.subject()).startsWith("042917");
        assertThat(mail.text()).contains("042917").contains("10 minutes").contains("ignore this email");
        assertThat(mail.html()).contains("042917").contains("10 minutes");
    }

    @Test
    void recipientsAreMaskedInLogs() {
        assertThat(SmtpOtpSender.mask("asha@demo.edu")).isEqualTo("a***@demo.edu");
        assertThat(SmtpOtpSender.mask("broken")).isEqualTo("***");
    }

    @Test
    void smtpSenderRefusesToStartWithoutAMailServer() {
        MockEnvironment env = new MockEnvironment();
        var none = new StaticListableBeanFactory().getBeanProvider(JavaMailSender.class);
        assertThatThrownBy(() -> new SmtpOtpSender(none, new OtpProperties("smtp", "RidePool <a@b.c>", false, 0), AUTH, env))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MAIL_HOST");
    }

    @Test
    void smtpSenderRefusesToStartWithoutAFromAddress() {
        MockEnvironment env = new MockEnvironment().withProperty("spring.mail.host", "smtp.example.com");
        var mail = providerOf(new JavaMailSenderImpl());
        assertThatThrownBy(() -> new SmtpOtpSender(mail, new OtpProperties("smtp", "", false, 0), AUTH, env))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MAIL_FROM");
    }

    @Test
    void codesAreNeverLoggedOutsideDev() {
        MockEnvironment prod = new MockEnvironment().withProperty("spring.mail.host", "smtp.example.com");
        prod.setActiveProfiles("prod");
        var mail = providerOf(new JavaMailSenderImpl());
        assertThatThrownBy(() -> new SmtpOtpSender(mail, new OtpProperties("smtp", "RidePool <a@b.c>", true, 0), AUTH, prod))
                .hasMessageContaining("dev-only");
        assertThatThrownBy(() -> new LoggingOtpSender(prod)).hasMessageContaining("dev-only");
    }

    private static org.springframework.beans.factory.ObjectProvider<JavaMailSender> providerOf(JavaMailSender sender) {
        StaticListableBeanFactory factory = new StaticListableBeanFactory();
        factory.addBean("mailSender", sender);
        return factory.getBeanProvider(JavaMailSender.class);
    }
}
