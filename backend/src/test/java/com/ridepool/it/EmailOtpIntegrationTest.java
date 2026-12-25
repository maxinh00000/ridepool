package com.ridepool.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridepool.it.ApiClient.Resp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * The real delivery path: the app emails the code over SMTP to a Mailpit container, the test reads
 * the email through Mailpit's API, extracts the code and signs in with it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ridepool.otp.sender=smtp",
        "ridepool.otp.from=RidePool <no-reply@ridepool.test>",
        "spring.mail.properties.mail.smtp.auth=false",
        "spring.mail.properties.mail.smtp.starttls.enable=false",
        "spring.mail.properties.mail.smtp.starttls.required=false",
})
@ActiveProfiles("test")
@Import(TestInfra.class)
@Testcontainers
class EmailOtpIntegrationTest {

    @Container
    static final GenericContainer<?> MAILPIT = new GenericContainer<>(DockerImageName.parse("axllent/mailpit:v1.27"))
            .withExposedPorts(1025, 8025);

    @DynamicPropertySource
    static void mail(DynamicPropertyRegistry registry) {
        registry.add("spring.mail.host", MAILPIT::getHost);
        registry.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
    }

    private static final Pattern CODE = Pattern.compile("\\b(\\d{6})\\b");

    @Autowired Environment env;

    @Test
    void theCodeArrivesByEmailAndSignsTheUserIn() {
        ApiClient api = new ApiClient(Integer.parseInt(env.getProperty("local.server.port")));
        assertThat(api.postAdmin("/api/v1/admin/tenants", "test-admin-token",
                Map.of("slug", "mail-campus", "name", "Mail Campus", "domains", List.of("mail.edu"))).status()).isEqualTo(201);

        long started = System.nanoTime();
        Resp requested = api.post("/api/v1/auth/otp/request", null, Map.of("email", "neha@mail.edu"));
        long requestMs = (System.nanoTime() - started) / 1_000_000;
        assertThat(requested.status()).isEqualTo(202);

        Map<String, Object> message = awaitEmailTo("neha@mail.edu");
        assertThat(String.valueOf(message.get("Subject"))).endsWith("is your RidePool sign-in code");
        @SuppressWarnings("unchecked") Map<String, Object> from = (Map<String, Object>) message.get("From");
        assertThat(from.get("Address")).isEqualTo("no-reply@ridepool.test");
        assertThat(String.valueOf(message.get("HTML"))).contains("sign-in code");

        Matcher m = CODE.matcher(String.valueOf(message.get("Text")));
        assertThat(m.find()).as("6-digit code in the email body").isTrue();
        Resp verified = api.post("/api/v1/auth/otp/verify", null, Map.of("email", "neha@mail.edu", "code", m.group(1)));
        assertThat(verified.status()).isEqualTo(200);
        assertThat(verified.str("accessToken")).isNotBlank();

        // SMTP runs off the request thread, so the request itself stays fast.
        assertThat(requestMs).as("request latency in ms").isLessThan(2000);
    }

    private static Map<String, Object> awaitEmailTo(String address) {
        RestClient mailpit = RestClient.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025));
        Instant deadline = Instant.now().plus(Duration.ofSeconds(15));
        while (Instant.now().isBefore(deadline)) {
            @SuppressWarnings("unchecked")
            Map<String, Object> search = mailpit.get().uri("/api/v1/search?query={q}", "to:" + address)
                    .retrieve().body(Map.class);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> messages = (List<Map<String, Object>>) search.get("messages");
            if (messages != null && !messages.isEmpty()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> full = mailpit.get().uri("/api/v1/message/{id}", messages.get(0).get("ID"))
                        .retrieve().body(Map.class);
                return full;
            }
            try { Thread.sleep(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        throw new AssertionError("No email to " + address + " within 15 s");
    }
}
