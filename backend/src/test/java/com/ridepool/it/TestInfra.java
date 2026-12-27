package com.ridepool.it;

import com.ridepool.auth.OtpSender;
import com.ridepool.notify.EmailGateway;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Real PostGIS and Redis in Docker, plus an OTP sender and an email gateway that remember what they sent. */
@TestConfiguration(proxyBeanMethods = false)
public class TestInfra {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgis() {
        return new PostgreSQLContainer(DockerImageName.parse("postgis/postgis:17-3.5").asCompatibleSubstituteFor("postgres"));
    }

    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redis() {
        return new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);
    }

    @Bean
    @ConditionalOnProperty(name = "ridepool.otp.sender", havingValue = "capture")
    CapturingOtpSender capturingOtpSender() {
        return new CapturingOtpSender();
    }

    public static class CapturingOtpSender implements OtpSender {
        private final Map<String, String> lastCode = new ConcurrentHashMap<>();

        @Override
        public void send(String email, String code) {
            lastCode.put(email, code);
        }

        public String codeFor(String email) {
            return lastCode.get(email);
        }
    }

    @Bean
    @ConditionalOnProperty(name = "ridepool.notifications.sender", havingValue = "capture")
    CapturingEmailGateway capturingEmailGateway() {
        return new CapturingEmailGateway();
    }

    /** Records notification emails; can be told to fail the next N sends, like a flaky SMTP server. */
    public static class CapturingEmailGateway implements EmailGateway {
        private final List<OutgoingEmail> sent = new CopyOnWriteArrayList<>();
        private final AtomicInteger failNext = new AtomicInteger();

        @Override
        public void send(OutgoingEmail email) {
            if (failNext.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                throw new IllegalStateException("421 Service not available (simulated)");
            }
            sent.add(email);
        }

        public List<OutgoingEmail> to(String address) {
            return sent.stream().filter(e -> e.to().equals(address)).toList();
        }

        public void failNext(int n) {
            failNext.set(n);
        }
    }
}
