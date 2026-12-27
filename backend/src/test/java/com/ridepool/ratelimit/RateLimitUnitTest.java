package com.ridepool.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.ridepool.common.RateLimitedException;
import com.ridepool.ratelimit.RateLimitProperties.Policy;
import com.ridepool.ratelimit.RateLimiter.Bucket;
import com.ridepool.ratelimit.RateLimiter.Decision;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;

class RateLimitUnitTest {

    @Test
    void ipv4AddressesAreTheirOwnBucket() {
        assertThat(RateLimitFilter.clientKey("203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(RateLimitFilter.clientKey("203.0.113.8")).isNotEqualTo(RateLimitFilter.clientKey("203.0.113.7"));
    }

    @Test
    void ipv6AddressesShareABucketPerSlash64() {
        // One home or phone gets a whole /64 and can pick any address in it.
        String a = RateLimitFilter.clientKey("2001:db8:1234:5678::1");
        String b = RateLimitFilter.clientKey("2001:db8:1234:5678:abcd:ef01:2345:6789");
        String other = RateLimitFilter.clientKey("2001:db8:1234:9999::1");
        assertThat(a).isEqualTo(b).isEqualTo("20010db812345678::/64");
        assertThat(other).isNotEqualTo(a);
        assertThat(RateLimitFilter.clientKey("::ffff:203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(RateLimitFilter.clientKey(null)).isEqualTo("unknown");
    }

    @Test
    void configurationOverridesDefaultsButCannotDropOrInventPolicies() {
        RateLimitProperties props = new RateLimitProperties(null,
                Map.of("otp-ip", new Policy(5, Duration.ofMinutes(1))));
        assertThat(props.enabled()).isTrue();
        assertThat(props.policy("otp-ip").capacity()).isEqualTo(5);
        assertThat(props.policy("tenant")).isEqualTo(RateLimitProperties.DEFAULTS.get("tenant"));
        assertThat(props.policies()).containsOnlyKeys(RateLimitProperties.DEFAULTS.keySet());

        assertThatThrownBy(() -> new RateLimitProperties(true, Map.of("otp_ip", new Policy(5, Duration.ofMinutes(1)))))
                .hasMessageContaining("Unknown rate-limit policy 'otp_ip'");
        assertThatThrownBy(() -> new Policy(0, Duration.ofSeconds(1))).hasMessageContaining("capacity");
        assertThatThrownBy(() -> new Policy(1, Duration.ZERO)).hasMessageContaining("refill-every");
    }

    @Test
    void whenRedisIsDownRequestsAreAllowed() {
        StringRedisTemplate down = mock(StringRedisTemplate.class, invocation -> {
            throw new RedisConnectionFailureException("Connection refused");
        });
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        RateLimiter limiter = new RateLimiter(down, new RateLimitProperties(true, null), meters);

        Decision d = limiter.tryAcquire(new Bucket(RateLimitProperties.API_USER, "u1"));

        assertThat(d.allowed()).isTrue();
        assertThat(meters.counter("ridepool.ratelimit.errors").count()).isEqualTo(1.0);
    }

    @Test
    void disabledLimiterNeverCallsRedis() {
        StringRedisTemplate untouchable = mock(StringRedisTemplate.class, invocation -> {
            throw new AssertionError("Redis must not be called");
        });
        RateLimiter limiter = new RateLimiter(untouchable, new RateLimitProperties(false, null), new SimpleMeterRegistry());
        assertThat(limiter.tryAcquire(new Bucket(RateLimitProperties.API_USER, "u1")).allowed()).isTrue();
    }

    @Test
    void retryAfterIsRoundedUpForPeople() {
        assertThat(RateLimitedException.seconds(Duration.ofMillis(1))).isEqualTo(1);
        assertThat(RateLimitedException.seconds(Duration.ofMillis(1001))).isEqualTo(2);
        assertThat(RateLimitedException.seconds(Duration.ZERO)).isEqualTo(1);
        assertThat(RateLimitedException.in(Duration.ofSeconds(1))).isEqualTo("in 1 second");
        assertThat(RateLimitedException.in(Duration.ofSeconds(40))).isEqualTo("in 40 seconds");
        assertThat(RateLimitedException.in(Duration.ofSeconds(150))).isEqualTo("in 3 minutes");
        assertThat(RateLimitedException.in(Duration.ofHours(2))).isEqualTo("in 2 hours");
    }
}
