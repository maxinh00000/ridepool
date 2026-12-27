package com.ridepool.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridepool.it.ApiClient.Resp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Blocking, reporting and suspension end to end, with the matching worker running: a block must
 * hold against automatic matching, not just against the join button.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ridepool.matching.enabled=true",
        "ridepool.matching.lease-ttl=3s",
        "ridepool.matching.rebalance-interval-ms=200",
        "ridepool.matching.poll-interval-ms=100",
        "ridepool.outbox.poll-interval-ms=100",
})
@ActiveProfiles("test")
@Import(TestInfra.class)
class SafetyIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger(5000);
    private static final Instant DEPART = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS);
    private static final Duration WAIT = Duration.ofSeconds(20);
    private static final String ADMIN = "test-admin-token";

    @Autowired Environment env;
    @Autowired TestInfra.CapturingOtpSender otp;
    @Autowired JdbcTemplate jdbc;

    ApiClient api;
    String domain;
    String slug;

    @BeforeEach
    void setUp() {
        api = new ApiClient(Integer.parseInt(env.getProperty("local.server.port")));
        int n = SEQ.incrementAndGet();
        domain = "safe" + n + ".edu";
        slug = "safe-" + n;
        assertThat(api.postAdmin("/api/v1/admin/tenants", ADMIN,
                Map.of("slug", slug, "name", "Safe " + n, "domains", List.of(domain))).status()).isEqualTo(201);
    }

    @Test
    void peopleWhoBlockedEachOtherAreNeverMatchedTogether() {
        Session asha = user("asha");
        Session ravi = user("ravi");
        assertThat(api.put("/api/v1/blocks/" + ravi.id(), asha.token(), null).status()).isEqualTo(204);
        assertThat(api.get("/api/v1/blocks", asha.token()).list()).extracting(b -> b.get("userId")).containsExactly(ravi.id());
        // The blocked side has no way to see it.
        assertThat(api.get("/api/v1/blocks", ravi.token()).list()).isEmpty();

        String ashaTrip = trip(asha);
        String raviTrip = trip(ravi);
        // Ravi's trip is processed by the worker (it is the newer one) and must not pair with Asha's.
        Session kiran = user("kiran");
        String kiranTrip = trip(kiran);
        await("kiran is matched", () -> groupOf(kiran, kiranTrip) != null);
        await("matching settled", () -> groupOf(asha, ashaTrip) != null || groupOf(ravi, raviTrip) != null);

        String ga = groupOf(asha, ashaTrip);
        String gr = groupOf(ravi, raviTrip);
        assertThat(ga == null || gr == null || !ga.equals(gr)).as("asha and ravi share no group").isTrue();
        assertThat(groupOf(kiran, kiranTrip)).isIn(ga, gr);
    }

    @Test
    void aBlockHidesTheGroupFromSuggestionsAndRefusesTheJoin() {
        Session asha = user("asha");
        Session ravi = user("ravi");
        String ashaTrip = trip(asha);
        Resp started = api.post("/api/v1/groups", asha.token(), Map.of("tripId", ashaTrip));
        assertThat(started.status()).isEqualTo(201);
        String groupId = String.valueOf(((Map<?, ?>) started.map().get("group")).get("id"));

        // Ravi blocked Asha: he must not land in her group, in either direction of the block.
        assertThat(api.put("/api/v1/blocks/" + asha.id(), ravi.token(), null).status()).isEqualTo(204);
        String raviTrip = trip(ravi);
        sleep(1500);   // give the worker every chance to (wrongly) put him in
        assertThat(groupOf(ravi, raviTrip)).isNull();
        assertThat(api.get("/api/v1/groups/suggestions?tripId=" + raviTrip, ravi.token()).list()).isEmpty();
        Resp join = api.post("/api/v1/groups/" + groupId + "/join", ravi.token(), Map.of("tripId", raviTrip));
        assertThat(join.status()).isEqualTo(409);
        assertThat(join.str("detail")).isEqualTo("You can't join this group");   // says nothing about who blocked whom

        // Control: someone unblocked is matched into the very same group.
        Session kiran = user("kiran");
        String kiranTrip = trip(kiran);
        await("kiran joins asha's group", () -> groupId.equals(groupOf(kiran, kiranTrip)));

        // Unblocking lets matching consider them again.
        assertThat(api.delete("/api/v1/blocks/" + asha.id(), ravi.token()).status()).isEqualTo(204);
        assertThat(api.get("/api/v1/groups/suggestions?tripId=" + raviTrip, ravi.token()).list())
                .extracting(g -> g.get("id")).contains(groupId);
    }

    @Test
    void reportsNeedASharedGroupAndGoToTheAdminQueue() {
        List<Session> ride = rideTogether("asha", "ravi");
        Session asha = ride.get(0);
        Session ravi = ride.get(1);
        String groupId = groupOf(asha, null);
        Session outsider = user("meera");

        // Someone outside the group cannot report a member, and nobody can report themselves.
        assertThat(api.post("/api/v1/groups/" + groupId + "/reports", outsider.token(),
                Map.of("userId", ravi.id(), "reason", "SPAM")).status()).isEqualTo(404);
        assertThat(api.post("/api/v1/groups/" + groupId + "/reports", asha.token(),
                Map.of("userId", outsider.id(), "reason", "SPAM")).status()).isEqualTo(404);
        assertThat(api.post("/api/v1/groups/" + groupId + "/reports", asha.token(),
                Map.of("userId", asha.id(), "reason", "SPAM")).status()).isEqualTo(400);
        assertThat(api.post("/api/v1/groups/" + groupId + "/reports", asha.token(),
                Map.of("userId", ravi.id(), "reason", "OTHER")).str("detail")).isEqualTo("Tell us what happened");

        Resp report = api.post("/api/v1/groups/" + groupId + "/reports", asha.token(),
                Map.of("userId", ravi.id(), "reason", "HARASSMENT", "details", "Kept messaging me at night", "block", true));
        assertThat(report.status()).isEqualTo(201);
        assertThat(report.map()).containsEntry("blocked", true).containsEntry("alreadyReported", false);
        assertThat(api.get("/api/v1/blocks", asha.token()).list()).extracting(b -> b.get("userId")).containsExactly(ravi.id());

        // Reporting again does not add a second report.
        Resp again = api.post("/api/v1/groups/" + groupId + "/reports", asha.token(),
                Map.of("userId", ravi.id(), "reason", "HARASSMENT"));
        assertThat(again.map()).containsEntry("alreadyReported", true);

        // The admin API needs the admin token, and shows the report with both people.
        assertThat(api.get("/api/v1/admin/reports", asha.token()).status()).isEqualTo(403);
        List<Map<String, Object>> queue = adminQueue();
        assertThat(queue).hasSize(1);
        Map<String, Object> item = queue.get(0);
        assertThat(item).containsEntry("reason", "HARASSMENT").containsEntry("details", "Kept messaging me at night");
        assertThat(((Map<?, ?>) item.get("reporter")).get("id")).isEqualTo(asha.id());
        assertThat(((Map<?, ?>) item.get("reported")).get("id")).isEqualTo(ravi.id());
        assertThat(((Map<?, ?>) item.get("reported")).get("suspended")).isEqualTo(false);

        Resp dismissed = api.postAdmin("/api/v1/admin/reports/" + item.get("id") + "/dismiss", ADMIN, Map.of("note", "Talked to both"));
        assertThat(dismissed.status()).isEqualTo(200);
        assertThat(dismissed.str("status")).isEqualTo("DISMISSED");
        assertThat(adminQueue()).isEmpty();
        // A single report never suspends anyone.
        assertThat(api.get("/api/v1/me", ravi.token()).status()).isEqualTo(200);
    }

    @Test
    void threeReportersSuspendSomeoneAtOnceAndAnAdminCanLiftIt() {
        List<Session> ride = rideTogether("vikram", "asha", "ravi", "kiran");
        Session vikram = ride.get(0);
        String groupId = groupOf(vikram, null);
        String vikramRefresh = vikram.refresh();

        for (int i = 1; i <= 3; i++) {
            Resp r = api.post("/api/v1/groups/" + groupId + "/reports", ride.get(i).token(),
                    Map.of("userId", vikram.id(), "reason", "UNSAFE_BEHAVIOUR"));
            assertThat(r.status()).isEqualTo(201);
            if (i < 3) assertThat(api.get("/api/v1/me", vikram.token()).status()).as("after %d reports", i).isEqualTo(200);
        }

        // His access token is still within its 15 minutes, but is refused at once...
        Resp me = api.get("/api/v1/me", vikram.token());
        assertThat(me.status()).isEqualTo(403);
        assertThat(me.str("detail")).startsWith("Your account is suspended");
        // ...his session cannot be refreshed, and he cannot sign in again.
        assertThat(api.post("/api/v1/auth/refresh", null, Map.of("refreshToken", vikramRefresh)).status()).isEqualTo(401);
        assertThat(signInStatus(vikram.email())).isEqualTo(403);
        // He was taken out of the group, which carries on with the other three; his trip is cancelled.
        Resp group = api.get("/api/v1/groups/" + groupId, ride.get(1).token());
        assertThat(membersOf(group)).extracting(m -> m.get("userId")).doesNotContain(vikram.id()).hasSize(3);
        assertThat(jdbc.queryForObject("SELECT status FROM trip_requests WHERE id = ?::uuid", String.class, vikram.tripId()))
                .isEqualTo("CANCELLED");
        // The reports stay open for a person to review.
        assertThat(adminQueue()).hasSize(3);

        Resp lifted = api.postAdmin("/api/v1/admin/users/" + vikram.id() + "/unsuspend", ADMIN, Map.of("note", "Misunderstanding"));
        assertThat(lifted.status()).isEqualTo(200);
        assertThat(lifted.map()).containsEntry("suspended", false);
        assertThat(adminQueue()).as("reviewed reports are closed").isEmpty();
        assertThat(signInStatus(vikram.email())).isEqualTo(200);
    }

    @Test
    void anAdminCanSuspendDirectly() {
        Session ravi = user("ravi");
        String pending = trip(ravi);

        Resp r = api.postAdmin("/api/v1/admin/users/" + ravi.id() + "/suspend", ADMIN, Map.of("reason", "Fake account"));
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.map()).containsEntry("suspended", true);
        assertThat(api.get("/api/v1/trips/mine", ravi.token()).status()).isEqualTo(403);
        assertThat(jdbc.queryForObject("SELECT status FROM trip_requests WHERE id = ?::uuid", String.class, pending))
                .as("a pending trip is cancelled, so matching never offers it").isEqualTo("CANCELLED");
        assertThat(api.postAdmin("/api/v1/admin/users/" + ravi.id() + "/suspend", "wrong-token", Map.of()).status()).isEqualTo(403);
    }

    // ------------------------------------------------------------------ helpers

    private record Session(String token, String refresh, String id, String email, String tripId) {
        Session withTrip(String t) { return new Session(token, refresh, id, email, t); }
    }

    private Session user(String name) {
        String email = name + SEQ.incrementAndGet() + "@" + domain;
        assertThat(api.post("/api/v1/auth/otp/request", null, Map.of("email", email)).status()).isEqualTo(202);
        Resp r = api.post("/api/v1/auth/otp/verify", null, Map.of("email", email, "code", otp.codeFor(email)));
        assertThat(r.status()).isEqualTo(200);
        return new Session(r.str("accessToken"), r.str("refreshToken"),
                String.valueOf(((Map<?, ?>) r.map().get("user")).get("id")), email, null);
    }

    private int signInStatus(String email) {
        api.post("/api/v1/auth/otp/request", null, Map.of("email", email));
        return api.post("/api/v1/auth/otp/verify", null, Map.of("email", email, "code", otp.codeFor(email))).status();
    }

    /** Signs the people in and lets the worker put their trips into one group, one at a time. */
    private List<Session> rideTogether(String... names) {
        List<Session> riders = new ArrayList<>();
        for (String name : names) {
            Session s = user(name);
            s = s.withTrip(trip(s));
            riders.add(s);
            if (riders.size() >= 2) {
                Session first = riders.get(0);
                Session now = s;
                await(name + " joins the group", () -> {
                    String g = groupOf(now, now.tripId());
                    return g != null && g.equals(groupOf(first, first.tripId()));
                });
            }
        }
        return List.copyOf(riders);
    }

    private String trip(Session s) {
        Map<String, Object> body = new HashMap<>();
        body.put("originLat", 12.8448); body.put("originLng", 77.6630); body.put("originLabel", "Campus");
        body.put("destLat", 13.1989); body.put("destLng", 77.7068); body.put("destLabel", "Airport");
        body.put("departEarliest", DEPART.toString());
        body.put("departLatest", DEPART.plus(2, ChronoUnit.HOURS).toString());
        body.put("seats", 1); body.put("bags", 0); body.put("womenOnly", false);
        Resp r = api.post("/api/v1/trips", s.token(), body);
        assertThat(r.status()).isEqualTo(201);
        return r.str("id");
    }

    /** The group of a trip, or with {@code tripId == null} of the user's only trip. */
    private String groupOf(Session s, String tripId) {
        return api.get("/api/v1/trips/mine", s.token()).list().stream()
                .filter(t -> tripId == null || tripId.equals(t.get("id")))
                .map(t -> t.get("groupId")).filter(Objects::nonNull).map(Object::toString)
                .findFirst().orElse(null);
    }

    private List<Map<String, Object>> adminQueue() {
        Resp r = api.getAdmin("/api/v1/admin/reports?tenant=" + slug, ADMIN);
        assertThat(r.status()).isEqualTo(200);
        return r.list();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> membersOf(Resp detail) {
        return (List<Map<String, Object>>) detail.map().get("members");
    }

    private static void await(String what, BooleanSupplier condition) {
        Instant deadline = Instant.now().plus(WAIT);
        while (Instant.now().isBefore(deadline)) {
            if (condition.getAsBoolean()) return;
            sleep(100);
        }
        throw new AssertionError("Timed out waiting for: " + what);
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
