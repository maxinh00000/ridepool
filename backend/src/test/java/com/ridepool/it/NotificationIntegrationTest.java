package com.ridepool.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridepool.it.ApiClient.Resp;
import com.ridepool.matching.Partitioner;
import com.ridepool.notify.EmailGateway.OutgoingEmail;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Notifications end to end, with real PostGIS and Redis: outbox -> relay -> rp:events -> notifier
 * -> notifications table -> dispatcher -> (captured) email. Covers the whole ride lifecycle,
 * opting out, a redelivered event, a flaky SMTP server and confirmation deadlines.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ridepool.matching.enabled=true",
        "ridepool.matching.lease-ttl=3s",
        "ridepool.matching.rebalance-interval-ms=200",
        "ridepool.matching.poll-interval-ms=100",
        "ridepool.outbox.poll-interval-ms=100",
        "ridepool.groups.sweep-interval-ms=200",
        "ridepool.notifications.consumer-poll-interval-ms=100",
        "ridepool.notifications.dispatch-interval-ms=100",
        "ridepool.notifications.app-url=https://ride.example.edu",
})
@ActiveProfiles("test")
@Import(TestInfra.class)
class NotificationIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger(7000);
    private static final Instant DEPART = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS);
    private static final Duration WAIT = Duration.ofSeconds(20);

    @Autowired Environment env;
    @Autowired TestInfra.CapturingOtpSender otp;
    @Autowired TestInfra.CapturingEmailGateway mail;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;

    ApiClient api;
    String domain;

    private record Session(String token, String userId, String email) {}

    @BeforeEach
    void setUp() {
        api = new ApiClient(Integer.parseInt(env.getProperty("local.server.port")));
        int n = SEQ.incrementAndGet();
        domain = "notify" + n + ".edu";
        assertThat(api.postAdmin("/api/v1/admin/tenants", "test-admin-token",
                Map.of("slug", "notify-" + n, "name", "Notify " + n, "domains", List.of(domain))).status()).isEqualTo(201);
    }

    // ------------------------------------------------------------------ helpers

    private Session user(String name) {
        String email = name.toLowerCase() + SEQ.incrementAndGet() + "@" + domain;
        api.post("/api/v1/auth/otp/request", null, Map.of("email", email));
        Resp r = api.post("/api/v1/auth/otp/verify", null, Map.of("email", email, "code", otp.codeFor(email), "displayName", name));
        assertThat(r.status()).isEqualTo(200);
        @SuppressWarnings("unchecked") Map<String, Object> u = (Map<String, Object>) r.map().get("user");
        return new Session(r.str("accessToken"), String.valueOf(u.get("id")), email);
    }

    private String airportTrip(Session s, String destLabel) {
        Map<String, Object> b = new HashMap<>();
        b.put("originLat", 12.8448); b.put("originLng", 77.6630); b.put("originLabel", "Campus");
        b.put("destLat", 13.1989); b.put("destLng", 77.7068); b.put("destLabel", destLabel);
        b.put("departEarliest", DEPART.toString());
        b.put("departLatest", DEPART.plus(2, ChronoUnit.HOURS).toString());
        b.put("seats", 1); b.put("bags", 1); b.put("womenOnly", false);
        Resp r = api.post("/api/v1/trips", s.token(), b);
        assertThat(r.status()).isEqualTo(201);
        return r.str("id");
    }

    private String groupIdOf(Session s, String tripId) {
        Object g = api.get("/api/v1/trips/mine", s.token()).list().stream()
                .filter(t -> tripId.equals(t.get("id"))).findFirst().orElseThrow().get("groupId");
        return g == null ? null : g.toString();
    }

    /** Two users posting the same airport trip, matched by the worker. Returns the group id. */
    private String matched(Session a, Session b) {
        String ta = airportTrip(a, "Airport");
        String tb = airportTrip(b, "Airport");
        await("matched", () -> groupIdOf(a, ta) != null && groupIdOf(a, ta).equals(groupIdOf(b, tb)));
        return groupIdOf(a, ta);
    }

    private List<String> subjects(Session s) {
        return mail.to(s.email()).stream().map(OutgoingEmail::subject).toList();
    }

    private OutgoingEmail emailWith(Session s, String subjectPart) {
        await(s.email() + " gets \"" + subjectPart + "\"", () -> subjects(s).stream().anyMatch(x -> x.contains(subjectPart)));
        return mail.to(s.email()).stream().filter(e -> e.subject().contains(subjectPart)).findFirst().orElseThrow();
    }

    private List<String> kinds(Session s) {
        return jdbc.queryForList("SELECT kind FROM notifications WHERE user_id = ?::uuid ORDER BY created_at",
                String.class, s.userId());
    }

    private void quiet() throws InterruptedException {
        await("outbox drained", () -> jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Integer.class) == 0);
        Thread.sleep(800);   // a few consumer and dispatcher rounds
    }

    private static void await(String what, BooleanSupplier condition) {
        Instant deadline = Instant.now().plus(WAIT);
        while (Instant.now().isBefore(deadline)) {
            if (condition.getAsBoolean()) return;
            try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
        throw new AssertionError("Timed out waiting for: " + what);
    }

    // ------------------------------------------------------------------ tests

    @Test
    void theWholeRideIsNarratedByEmailOnceEach() throws InterruptedException {
        Session a = user("Asha"), b = user("Ravi");
        String groupId = matched(a, b);

        OutgoingEmail match = emailWith(a, "You're matched for your ride to Airport");
        assertThat(match.text()).contains("Asha", "Ravi", "Confirm your seat by", "https://ride.example.edu/groups/" + groupId);
        assertThat(match.html()).contains("href=\"https://ride.example.edu/groups/" + groupId + "\"");
        emailWith(b, "You're matched");

        for (Session s : List.of(a, b)) {
            assertThat(api.post("/api/v1/groups/" + groupId + "/confirm", s.token(), null).status()).isEqualTo(200);
        }
        assertThat(emailWith(b, "Your ride to Airport is confirmed").text()).contains("Phone numbers are now visible");
        emailWith(a, "is confirmed");

        api.patch("/api/v1/me", a.token(), Map.of("upiId", "asha@okaxis"));
        assertThat(api.post("/api/v1/groups/" + groupId + "/fare", a.token(), Map.of("totalPaise", 90050)).status()).isEqualTo(201);
        OutgoingEmail booked = emailWith(b, "Asha booked the cab: your share is ₹450.25");
        assertThat(booked.text()).contains("for ₹900.50");

        assertThat(api.post("/api/v1/groups/" + groupId + "/fare/shares/" + b.userId() + "/paid", b.token(), null).status()).isEqualTo(200);
        emailWith(a, "Ravi says they paid you ₹450.25");

        quiet();
        assertThat(kinds(a)).containsExactly("MATCHED", "LOCKED", "PAID");
        assertThat(kinds(b)).containsExactly("MATCHED", "LOCKED", "BOOKED");
        assertThat(subjects(a)).hasSize(3);   // the payer is not told about their own booking
        assertThat(subjects(b)).hasSize(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE group_id = ?::uuid AND status <> 'SENT'",
                Integer.class, groupId)).isZero();
    }

    @Test
    void someoneWhoTurnedEmailsOffGetsNone() throws InterruptedException {
        Session a = user("Asha"), b = user("Ravi");
        Resp off = api.patch("/api/v1/me", b.token(), Map.of("emailNotifications", false));
        assertThat(off.status()).isEqualTo(200);
        assertThat(off.map().get("emailNotifications")).isEqualTo(false);

        matched(a, b);
        emailWith(a, "You're matched");
        quiet();
        assertThat(subjects(b)).isEmpty();
        assertThat(kinds(b)).isEmpty();
    }

    @Test
    void aRedeliveredEventSendsNothingTwice() throws InterruptedException {
        Session a = user("Asha"), b = user("Ravi");
        String groupId = matched(a, b);
        emailWith(a, "You're matched");
        emailWith(b, "You're matched");
        quiet();

        // Publish the group.created event to the stream a second time, as a relay crash between
        // XADD and commit would.
        List<MapRecord<String, Object, Object>> all = redis.opsForStream().range(Partitioner.EVENTS_STREAM, Range.unbounded());
        MapRecord<String, Object, Object> created = all.stream()
                .filter(r -> "group.created".equals(r.getValue().get("eventType")) && groupId.equals(r.getValue().get("aggregateId")))
                .findFirst().orElseThrow();
        Map<String, String> copy = new HashMap<>();
        created.getValue().forEach((k, v) -> copy.put(String.valueOf(k), String.valueOf(v)));
        redis.opsForStream().add(StreamRecords.newRecord().in(Partitioner.EVENTS_STREAM).ofMap(copy));

        quiet();
        assertThat(kinds(a)).containsExactly("MATCHED");
        assertThat(subjects(a)).hasSize(1);
        assertThat(subjects(b)).hasSize(1);
    }

    @Test
    void aFailedSendIsRetriedLater() throws InterruptedException {
        Session a = user("Asha"), b = user("Ravi");
        mail.failNext(2);   // both "matched" emails hit a flaky SMTP server
        String groupId = matched(a, b);

        await("both attempts failed", () -> jdbc.queryForObject(
                "SELECT count(*) FROM notifications WHERE group_id = ?::uuid AND attempts = 1 AND last_error IS NOT NULL",
                Integer.class, groupId) == 2);
        assertThat(jdbc.queryForObject("SELECT bool_and(status = 'PENDING' AND next_attempt_at > now()) FROM notifications "
                + "WHERE group_id = ?::uuid", Boolean.class, groupId)).as("waiting for the retry").isTrue();
        assertThat(subjects(a)).isEmpty();

        jdbc.update("UPDATE notifications SET next_attempt_at = now() WHERE group_id = ?::uuid", groupId);   // skip the backoff
        emailWith(a, "You're matched");
        emailWith(b, "You're matched");
        assertThat(jdbc.queryForList("SELECT status || ':' || attempts FROM notifications WHERE group_id = ?::uuid",
                String.class, groupId)).containsOnly("SENT:2");
    }

    @Test
    void missingTheDeadlineIsExplainedToBothSides() {
        Session a = user("Asha"), b = user("Ravi");
        String groupId = matched(a, b);
        assertThat(api.post("/api/v1/groups/" + groupId + "/confirm", a.token(), null).status()).isEqualTo(200);

        jdbc.update("UPDATE ride_groups SET confirm_deadline = now() - interval '1 minute' WHERE id = ?::uuid", groupId);

        // B never confirmed: their seat is released. A confirmed but is now alone: back to the pool.
        assertThat(emailWith(b, "Your seat to Airport was released").text()).contains("Post a trip: https://ride.example.edu/trips/new");
        assertThat(emailWith(a, "Still looking for co-riders to Airport").text()).contains("back in the pool");
    }

    @Test
    void userTypedPlaceNamesAreEscapedInHtml() {
        Session a = user("Asha"), b = user("Ravi");
        String ta = airportTrip(a, "<b>KIA</b> & \"T2\"");
        String tb = airportTrip(b, "<b>KIA</b> & \"T2\"");
        await("matched", () -> groupIdOf(a, ta) != null && groupIdOf(a, ta).equals(groupIdOf(b, tb)));

        OutgoingEmail m = emailWith(a, "You're matched");
        assertThat(m.html()).contains("&lt;b&gt;KIA&lt;/b&gt; &amp; &quot;T2&quot;").doesNotContain("<b>KIA</b>");
        assertThat(m.text()).contains("<b>KIA</b> & \"T2\"");   // plain text is shown as text
    }
}
