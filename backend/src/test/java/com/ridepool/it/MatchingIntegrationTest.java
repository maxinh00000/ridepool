package com.ridepool.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridepool.it.ApiClient.Resp;
import com.ridepool.matching.PartitionLeaseManager;
import com.ridepool.matching.Partitioner;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Milestone 2 end to end, with real PostGIS and Redis: outbox relay, partitioned matching worker,
 * confirmations and deadlines, idempotent requests, and a worker crash in the middle of matching.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ridepool.matching.enabled=true",
        "ridepool.matching.lease-ttl=3s",
        "ridepool.matching.rebalance-interval-ms=200",
        "ridepool.matching.poll-interval-ms=100",
        "ridepool.matching.claim-idle=1s",
        "ridepool.outbox.poll-interval-ms=100",
        "ridepool.groups.sweep-interval-ms=200",
})
@ActiveProfiles("test")
@Import(TestInfra.class)
class MatchingIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger(1000);
    private static final Instant DEPART = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS);
    private static final Duration WAIT = Duration.ofSeconds(20);

    @Autowired Environment env;
    @Autowired TestInfra.CapturingOtpSender otp;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired PartitionLeaseManager leases;

    ApiClient api;
    String domain;

    @BeforeEach
    void setUp() {
        api = new ApiClient(Integer.parseInt(env.getProperty("local.server.port")));
        int n = SEQ.incrementAndGet();
        domain = "m2campus" + n + ".edu";
        Resp r = api.postAdmin("/api/v1/admin/tenants", "test-admin-token",
                Map.of("slug", "m2-campus-" + n, "name", "Campus " + n, "domains", List.of(domain)));
        assertThat(r.status()).isEqualTo(201);
    }

    // ------------------------------------------------------------------ helpers

    private record Session(String token, String userId) {}

    private Session user(String name) {
        String email = name + SEQ.incrementAndGet() + "@" + domain;
        api.post("/api/v1/auth/otp/request", null, Map.of("email", email));
        Resp r = api.post("/api/v1/auth/otp/verify", null, Map.of("email", email, "code", otp.codeFor(email)));
        assertThat(r.status()).isEqualTo(200);
        @SuppressWarnings("unchecked") Map<String, Object> u = (Map<String, Object>) r.map().get("user");
        return new Session(r.str("accessToken"), String.valueOf(u.get("id")));
    }

    private static Map<String, Object> airportTripBody(int seats) {
        Map<String, Object> body = new HashMap<>();
        body.put("originLat", 12.8448); body.put("originLng", 77.6630); body.put("originLabel", "Campus");
        body.put("destLat", 13.1989); body.put("destLng", 77.7068); body.put("destLabel", "Airport");
        body.put("departEarliest", DEPART.toString());
        body.put("departLatest", DEPART.plus(2, ChronoUnit.HOURS).toString());
        body.put("seats", seats); body.put("bags", 1); body.put("womenOnly", false);
        return body;
    }

    private String airportTrip(Session s) {
        Resp r = api.post("/api/v1/trips", s.token(), airportTripBody(1));
        assertThat(r.status()).isEqualTo(201);
        return r.str("id");
    }

    private Map<String, Object> trip(Session s, String tripId) {
        return api.get("/api/v1/trips/mine", s.token()).list().stream()
                .filter(t -> tripId.equals(t.get("id"))).findFirst().orElseThrow();
    }

    private String groupIdOf(Session s, String tripId) {
        Object g = trip(s, tripId).get("groupId");
        return g == null ? null : g.toString();
    }

    private static void await(String what, BooleanSupplier condition) {
        Instant deadline = Instant.now().plus(WAIT);
        while (Instant.now().isBefore(deadline)) {
            if (condition.getAsBoolean()) return;
            try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
        throw new AssertionError("Timed out waiting for: " + what);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> groupOf(Resp detail) {
        return (Map<String, Object>) detail.map().get("group");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> membersOf(Resp detail) {
        return (List<Map<String, Object>>) detail.map().get("members");
    }

    /** Invariants that must hold whatever happened: seat counts add up and no trip is in two groups. */
    private void assertGroupInvariants() {
        Integer badSeats = jdbc.queryForObject("""
                SELECT count(*) FROM ride_groups g
                WHERE g.seats_taken <> COALESCE((SELECT sum(t.seats) FROM group_members m
                                                 JOIN trip_requests t ON t.id = m.trip_request_id
                                                 WHERE m.group_id = g.id), 0)
                """, Integer.class);
        assertThat(badSeats).as("groups whose seats_taken disagrees with their members").isZero();
        Integer mismatched = jdbc.queryForObject("""
                SELECT count(*) FROM trip_requests t
                LEFT JOIN group_members m ON m.trip_request_id = t.id
                WHERE (t.status = 'MATCHED') <> (m.group_id IS NOT NULL)
                   OR (t.status = 'MATCHED' AND t.group_id <> m.group_id)
                """, Integer.class);
        assertThat(mismatched).as("trips whose status/group disagree with group_members").isZero();
    }

    // ------------------------------------------------------------------ tests

    @Test
    void twoCompatibleTripsAreGroupedAutomaticallyAndAThirdJoinsTheSameGroup() {
        Session a = user("asha"), b = user("ravi"), c = user("meera");
        String ta = airportTrip(a);
        String tb = airportTrip(b);

        await("A and B matched", () -> groupIdOf(a, ta) != null && groupIdOf(b, tb) != null);
        String groupId = groupIdOf(a, ta);
        assertThat(groupIdOf(b, tb)).isEqualTo(groupId);

        Resp detail = api.get("/api/v1/groups/" + groupId, a.token());
        assertThat(groupOf(detail).get("status")).isEqualTo("FORMING");
        assertThat(groupOf(detail).get("confirmDeadline")).isNotNull();

        String tc = airportTrip(c);
        await("C joined", () -> groupId.equals(groupIdOf(c, tc)));
        assertThat(membersOf(api.get("/api/v1/groups/" + groupId, a.token()))).hasSize(3);
        assertGroupInvariants();
    }

    @Test
    void tripsToDifferentPlacesAreNotGrouped() throws InterruptedException {
        Session a = user("asha"), b = user("ravi");
        String ta = airportTrip(a);
        Map<String, Object> majestic = airportTripBody(1);
        majestic.put("destLat", 12.9767); majestic.put("destLng", 77.5713); majestic.put("destLabel", "Majestic");
        String tb = api.post("/api/v1/trips", b.token(), majestic).str("id");

        await("both events consumed", () -> jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE aggregate_id IN (?::uuid, ?::uuid) AND published_at IS NULL",
                Integer.class, ta, tb) == 0);
        Thread.sleep(1000);   // give the worker time to (wrongly) match them
        assertThat(trip(a, ta).get("status")).isEqualTo("PENDING");
        assertThat(trip(b, tb).get("status")).isEqualTo("PENDING");
    }

    @Test
    void whenEveryoneConfirmsTheGroupLocksAndPhonesAreShared() {
        Session a = user("asha"), b = user("ravi");
        jdbc.update("UPDATE users SET phone = '+919800000001' WHERE id = ?::uuid", a.userId());
        jdbc.update("UPDATE users SET phone = '+919800000002' WHERE id = ?::uuid", b.userId());
        String ta = airportTrip(a);
        String tb = airportTrip(b);
        await("matched", () -> groupIdOf(a, ta) != null && groupIdOf(a, ta).equals(groupIdOf(b, tb)));
        String groupId = groupIdOf(a, ta);

        Resp first = api.post("/api/v1/groups/" + groupId + "/confirm", a.token(), null);
        assertThat(first.status()).isEqualTo(200);
        assertThat(groupOf(first).get("status")).isEqualTo("FORMING");
        assertThat(membersOf(first)).allSatisfy(m -> assertThat(m.get("phone")).isNull());

        Resp second = api.post("/api/v1/groups/" + groupId + "/confirm", b.token(), null);
        assertThat(groupOf(second).get("status")).isEqualTo("LOCKED");
        assertThat(membersOf(second)).extracting(m -> m.get("phone"))
                .containsExactlyInAnyOrder("+919800000001", "+919800000002");

        // A locked group takes no more members and cannot be left from here.
        assertThat(api.post("/api/v1/groups/" + groupId + "/leave", a.token(), null).status()).isEqualTo(409);
    }

    @Test
    void atTheDeadlineUnconfirmedMembersAreDroppedAndTheGroupLocksWithTheRest() {
        Session a = user("asha"), b = user("ravi"), c = user("meera");
        String ta = airportTrip(a);
        String tb = airportTrip(b);
        await("A+B matched", () -> groupIdOf(a, ta) != null && groupIdOf(a, ta).equals(groupIdOf(b, tb)));
        String groupId = groupIdOf(a, ta);
        String tc = airportTrip(c);
        await("C joined", () -> groupId.equals(groupIdOf(c, tc)));

        api.post("/api/v1/groups/" + groupId + "/confirm", a.token(), null);
        api.post("/api/v1/groups/" + groupId + "/confirm", b.token(), null);
        jdbc.update("UPDATE ride_groups SET confirm_deadline = now() - interval '1 second' WHERE id = ?::uuid", groupId);

        await("sweeper processed the group", () -> "LOCKED".equals(groupOf(api.get("/api/v1/groups/" + groupId, a.token())).get("status")));
        assertThat(membersOf(api.get("/api/v1/groups/" + groupId, a.token()))).hasSize(2);
        assertThat(trip(c, tc).get("status")).isEqualTo("EXPIRED");
        assertGroupInvariants();
    }

    @Test
    void aGroupWithFewerThanTwoConfirmationsExpiresAndTheConfirmedMemberIsRematched() {
        Session a = user("asha"), b = user("ravi");
        String ta = airportTrip(a);
        String tb = airportTrip(b);
        await("matched", () -> groupIdOf(a, ta) != null && groupIdOf(a, ta).equals(groupIdOf(b, tb)));
        String groupId = groupIdOf(a, ta);

        api.post("/api/v1/groups/" + groupId + "/confirm", a.token(), null);
        jdbc.update("UPDATE ride_groups SET confirm_deadline = now() - interval '1 second' WHERE id = ?::uuid", groupId);

        await("group expired", () -> "EXPIRED".equals(jdbc.queryForObject(
                "SELECT status FROM ride_groups WHERE id = ?::uuid", String.class, groupId)));
        assertThat(trip(b, tb).get("status")).isEqualTo("EXPIRED");
        // A went back to the pool (trip.released) and a newcomer is matched with them.
        Session c = user("meera");
        String tc = airportTrip(c);
        await("A rematched with C", () -> groupIdOf(a, ta) != null && groupIdOf(a, ta).equals(groupIdOf(c, tc)));
        assertThat(groupIdOf(a, ta)).isNotEqualTo(groupId);
        assertGroupInvariants();
    }

    @Test
    void idempotencyKeysReplayTheFirstResponseAndRejectADifferentBody() {
        Session a = user("asha");
        String key = UUID.randomUUID().toString();
        Resp first = api.postIdempotent("/api/v1/trips", a.token(), airportTripBody(1), key);
        Resp retry = api.postIdempotent("/api/v1/trips", a.token(), airportTripBody(1), key);

        assertThat(first.status()).isEqualTo(201);
        assertThat(retry.status()).isEqualTo(201);
        assertThat(retry.str("id")).isEqualTo(first.str("id"));
        assertThat(retry.headers().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(api.get("/api/v1/trips/mine", a.token()).list()).hasSize(1);

        assertThat(api.postIdempotent("/api/v1/trips", a.token(), airportTripBody(2), key).status()).isEqualTo(422);

        // Keys are per user: someone else using the same key is unaffected.
        Session b = user("ravi");
        Resp other = api.postIdempotent("/api/v1/trips", b.token(), airportTripBody(1), key);
        assertThat(other.status()).isEqualTo(201);
        assertThat(other.str("id")).isNotEqualTo(first.str("id"));
    }

    /**
     * Chaos drill: a worker node takes the partitions, reads the trip events and dies before
     * acknowledging them. The surviving node must take over the partitions once the dead node's
     * leases expire, claim the stranded messages and match every trip exactly once. A duplicate
     * delivery of the same event afterwards must change nothing.
     */
    @Test
    void aWorkerThatDiesMidMatchingLosesNoTripAndDoubleAssignsNone() {
        String deadNode = "dead-node-" + UUID.randomUUID();
        // 1. The "dead" node grabs every partition lease (as if it won them); our node loses them.
        for (int p = 0; p < 8; p++) {
            redis.opsForValue().set("rp:lease:" + p, deadNode, Duration.ofSeconds(60));
            ensureGroup(Partitioner.stream(p));
        }
        await("live node gave up its partitions", () -> leases.ownedPartitions().isEmpty());

        // 2. Trips are created; the relay publishes them; the dead node reads them and never acks.
        Session a = user("asha"), b = user("ravi"), c = user("meera"), d = user("kiran");
        List<String> tripIds = List.of(airportTrip(a), airportTrip(b), airportTrip(c), airportTrip(d));
        await("events published", () -> jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE event_type = 'trip.created' AND published_at IS NULL",
                Integer.class) == 0);
        int stranded = 0;
        for (int p = 0; p < 8; p++) {
            List<MapRecord<String, Object, Object>> got = redis.opsForStream().read(
                    Consumer.from(Partitioner.CONSUMER_GROUP, deadNode), StreamReadOptions.empty().count(100),
                    StreamOffset.create(Partitioner.stream(p), ReadOffset.lastConsumed()));
            stranded += got == null ? 0 : got.stream()
                    .filter(r -> tripIds.contains(String.valueOf(r.getValue().get("aggregateId")))).count();
        }
        assertThat(stranded).as("events the dead node took and never acknowledged").isEqualTo(4);
        assertThat(tripIds).allSatisfy(id -> assertThat(jdbc.queryForObject(
                "SELECT status FROM trip_requests WHERE id = ?::uuid", String.class, id)).isEqualTo("PENDING"));

        // 3. The dead node's leases expire (fast-forwarded by deleting them); our node takes over,
        //    claims the stranded messages once they have been idle for claim-idle, and matches.
        for (int p = 0; p < 8; p++) redis.delete("rp:lease:" + p);
        await("all four trips matched", () -> jdbc.queryForObject(
                "SELECT count(*) FROM trip_requests WHERE id = ANY(?::uuid[]) AND status = 'MATCHED'",
                Integer.class, "{" + String.join(",", tripIds) + "}") == 4);
        Integer groups = jdbc.queryForObject(
                "SELECT count(DISTINCT group_id) FROM trip_requests WHERE id = ANY(?::uuid[])",
                Integer.class, "{" + String.join(",", tripIds) + "}");
        assertThat(groups).as("four 1-seat trips fill exactly one 4-seat cab").isEqualTo(1);
        assertThat(leases.ownedPartitions()).hasSize(8);

        // 4. Nothing left pending in Redis, and a duplicate delivery is a no-op.
        await("no pending messages", () -> {
            long pending = 0;
            for (int p = 0; p < 8; p++) {
                var summary = redis.opsForStream().pending(Partitioner.stream(p), Partitioner.CONSUMER_GROUP);
                pending += summary == null ? 0 : summary.getTotalPendingMessages();
            }
            return pending == 0;
        });
        jdbc.update("UPDATE outbox_events SET published_at = NULL WHERE aggregate_id = ?::uuid AND event_type = 'trip.created'",
                tripIds.get(0));
        await("duplicate republished", () -> jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE aggregate_id = ?::uuid AND published_at IS NULL",
                Integer.class, tripIds.get(0)) == 0);
        try { Thread.sleep(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        Integer members = jdbc.queryForObject(
                "SELECT count(*) FROM group_members WHERE trip_request_id = ANY(?::uuid[])",
                Integer.class, "{" + String.join(",", tripIds) + "}");
        assertThat(members).isEqualTo(4);
        assertGroupInvariants();
    }

    private void ensureGroup(String stream) {
        try {
            redis.execute((org.springframework.data.redis.core.RedisCallback<Object>) conn -> {
                conn.streamCommands().xGroupCreate(stream.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        Partitioner.CONSUMER_GROUP, ReadOffset.from("0"), true);
                return null;
            });
        } catch (DataAccessException e) {
            if (!com.ridepool.matching.MatchingWorker.isBusyGroup(e)) throw e;
        }
    }
}
