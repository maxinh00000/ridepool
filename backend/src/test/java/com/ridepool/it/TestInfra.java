package com.ridepool.it;

import com.ridepool.auth.OtpSender;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Real PostGIS in Docker + an OTP sender that remembers codes so tests can sign in. */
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
}
