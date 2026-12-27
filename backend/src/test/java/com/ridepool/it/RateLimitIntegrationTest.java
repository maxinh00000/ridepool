package com.ridepool.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridepool.it.ApiClient.Resp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * The limits against real Redis, with tiny buckets so each one runs out within a test. Every test
 * signs its users in first and then empties the buckets, so the sign-ins do not count.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ridepool.rate-limit.enabled=true",
        "ridepool.rate-limit.policies.otp-ip.capacity=3",
        "ridepool.rate-limit.policies.otp-ip.refill-every=1h",
        "ridepool.rate-limit.policies.api-user.capacity=6",
        "ridepool.rate-limit.policies.api-user.refill-every=1h",
        "ridepool.rate-limit.policies.trip-create.capacity=2",
        "ridepool.rate-limit.policies.trip-create.refill-every=1h",
        "ridepool.rate-limit.policies.chat-user.capacity=2",
        "ridepool.rate-limit.policies.chat-user.refill-every=500ms",
        "ridepool.rate-limit.policies.tenant.capacity=10",
        "ridepool.rate-limit.policies.tenant.refill-every=1h",
})
@ActiveProfiles("test")
@Import(TestInfra.class)
class RateLimitIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final Instant DEPART = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS);

    @Autowired Environment env;
    @Autowired TestInfra.CapturingOtpSender otp;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;

    ApiClient api;

    @BeforeEach
    void setUp() {
        api = new ApiClient(Integer.parseInt(env.getProperty("local.server.port")));
        resetLimits();
    }

    @Test
    void signInCodesAreLimitedPerAddress() {
        String domain = newTenant();
        resetLimits();

        for (int i = 3; i >= 1; i--) {
            Resp r = api.post("/api/v1/auth/otp/request", null, Map.of("email", "a" + i + "@" + domain));
            assertThat(r.status()).isEqualTo(202);
            assertThat(r.headers().getFirst("RateLimit-Limit")).isEqualTo("3");
            assertThat(r.headers().getFirst("RateLimit-Remaining")).isEqualTo(String.valueOf(i - 1));
        }

        String blocked = "blocked@" + domain;
        Resp r = api.post("/api/v1/auth/otp/request", null, Map.of("email", blocked));
        assertThat(r.status()).isEqualTo(429);
        assertThat(r.headers().getContentType().toString()).startsWith("application/problem+json");
        assertThat(Long.parseLong(r.headers().getFirst("Retry-After"))).isBetween(3500L, 3600L);
        assertThat(r.str("detail")).startsWith("Too many sign-in attempts from your network; please try again in");
        assertThat(otp.codeFor(blocked)).as("no code was sent").isNull();

        // Guessing codes draws on the same bucket.
        Resp guess = api.post("/api/v1/auth/otp/verify", null, Map.of("email", "a1@" + domain, "code", "000000"));
        assertThat(guess.status()).isEqualTo(429);
    }

    @Test
    void eachUserHasTheirOwnBudget() {
        String domain = newTenant();
        String asha = signIn("asha@" + domain);
        String ravi = signIn("ravi@" + domain);
        resetLimits();

        for (int i = 0; i < 6; i++) assertThat(api.get("/api/v1/me", asha).status()).isEqualTo(200);
        Resp refused = api.get("/api/v1/me", asha);
        assertThat(refused.status()).isEqualTo(429);
        assertThat(refused.str("detail")).startsWith("Too many requests; please try again in");
        assertThat(refused.headers().getFirst("Retry-After")).isNotBlank();

        Resp other = api.get("/api/v1/me", ravi);
        assertThat(other.status()).isEqualTo(200);
        assertThat(other.headers().getFirst("RateLimit-Remaining")).isEqualTo("3");   // tenant: 10 - 6 - 1
    }

    @Test
    void aBusyOrganizationCannotStarveAnother() {
        String busy = newTenant();
        String quiet = newTenant();
        String a = signIn("a@" + busy);
        String b = signIn("b@" + busy);
        String c = signIn("c@" + quiet);
        resetLimits();

        for (int i = 0; i < 6; i++) assertThat(api.get("/api/v1/me", a).status()).isEqualTo(200);
        for (int i = 0; i < 4; i++) assertThat(api.get("/api/v1/me", b).status()).isEqualTo(200);
        // b still has personal budget left, but the organization's bucket is empty.
        assertThat(api.get("/api/v1/me", b).status()).isEqualTo(429);
        assertThat(api.get("/api/v1/me", c).status()).isEqualTo(200);
    }

    @Test
    void tooManyNewTripsAreRefusedBeforeAnythingHappens() {
        String domain = newTenant();
        String asha = signIn("asha@" + domain);
        resetLimits();

        assertThat(api.post("/api/v1/trips", asha, airportTrip()).status()).isEqualTo(201);
        assertThat(api.post("/api/v1/trips", asha, airportTrip()).status()).isEqualTo(201);

        Resp third = api.postIdempotent("/api/v1/trips", asha, airportTrip(), "trip-3");
        assertThat(third.status()).isEqualTo(429);
        // Refused before IdempotencyFilter: the key was not claimed, so a retry is refused afresh
        // (later it would run), not answered with a stored 429.
        Resp retry = api.postIdempotent("/api/v1/trips", asha, airportTrip(), "trip-3");
        assertThat(retry.status()).isEqualTo(429);
        assertThat(retry.headers().getFirst("Idempotent-Replayed")).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_keys WHERE key = 'trip-3'", Long.class)).isZero();

        assertThat(api.get("/api/v1/trips/mine", asha).list()).hasSize(2);
    }

    @Test
    void chatIsLimitedPerUserAndRefills() throws InterruptedException {
        String domain = newTenant();
        String asha = signIn("asha@" + domain);
        Resp trip = api.post("/api/v1/trips", asha, airportTrip());
        Resp group = api.post("/api/v1/groups", asha, Map.of("tripId", trip.str("id")));
        assertThat(group.status()).isEqualTo(201);
        @SuppressWarnings("unchecked")
        String groupId = String.valueOf(((Map<String, Object>) group.map().get("group")).get("id"));
        String messages = "/api/v1/groups/" + groupId + "/messages";
        resetLimits();

        assertThat(api.post(messages, asha, Map.of("body", "hi")).status()).isEqualTo(201);
        assertThat(api.post(messages, asha, Map.of("body", "anyone?")).status()).isEqualTo(201);
        Resp tooFast = api.post(messages, asha, Map.of("body", "hello??"));
        assertThat(tooFast.status()).isEqualTo(429);
        assertThat(tooFast.headers().getFirst("Retry-After")).isEqualTo("1");
        assertThat(tooFast.str("detail")).startsWith("You're sending messages too fast");

        Thread.sleep(600);   // one token back every 500 ms
        assertThat(api.post(messages, asha, Map.of("body", "ok, waiting")).status()).isEqualTo(201);

        List<Map<String, Object>> history = api.get(messages, asha).list();
        assertThat(history).extracting(m -> m.get("body")).containsExactly("hi", "anyone?", "ok, waiting");
    }

    // ------------------------------------------------------------------ helpers

    private void resetLimits() {
        Set<String> keys = redis.keys("rl:*");
        if (keys != null && !keys.isEmpty()) redis.delete(keys);
    }

    private String newTenant() {
        int n = SEQ.incrementAndGet();
        String d = "limits" + n + ".edu";
        Resp r = api.postAdmin("/api/v1/admin/tenants", "test-admin-token",
                Map.of("slug", "limits-" + n, "name", "Limits " + n, "domains", List.of(d)));
        assertThat(r.status()).isEqualTo(201);
        return d;
    }

    private String signIn(String email) {
        resetLimits();   // otp-ip holds only 3: keep set-up sign-ins from using it up
        assertThat(api.post("/api/v1/auth/otp/request", null, Map.of("email", email)).status()).isEqualTo(202);
        Resp r = api.post("/api/v1/auth/otp/verify", null, Map.of("email", email, "code", otp.codeFor(email)));
        assertThat(r.status()).isEqualTo(200);
        return r.str("accessToken");
    }

    private static Map<String, Object> airportTrip() {
        Map<String, Object> body = new HashMap<>();
        body.put("originLat", 12.8448); body.put("originLng", 77.6630); body.put("originLabel", "Campus");
        body.put("destLat", 13.1989); body.put("destLng", 77.7068); body.put("destLabel", "Airport");
        body.put("departEarliest", DEPART.toString());
        body.put("departLatest", DEPART.plus(2, ChronoUnit.HOURS).toString());
        body.put("seats", 1); body.put("bags", 0); body.put("womenOnly", false);
        return body;
    }
}
