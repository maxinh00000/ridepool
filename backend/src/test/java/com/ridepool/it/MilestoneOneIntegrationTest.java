package com.ridepool.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridepool.it.ApiClient.Resp;
import java.lang.reflect.Type;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

/**
 * End-to-end milestone 1 flows against a real PostGIS database (Testcontainers):
 * sign-in, tenant isolation, trips, groups, concurrency on the last seat, chat over REST and WebSocket.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestInfra.class)
class MilestoneOneIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final Instant DEPART = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS);

    @Autowired Environment env;
    @Autowired TestInfra.CapturingOtpSender otp;

    ApiClient api;
    String domain;

    @BeforeEach
    void setUp() {
        api = new ApiClient(Integer.parseInt(env.getProperty("local.server.port")));
        domain = newTenant();
    }

    // ------------------------------------------------------------------ helpers

    private String newTenant() {
        int n = SEQ.incrementAndGet();
        String d = "campus" + n + ".edu";
        Resp r = api.postAdmin("/api/v1/admin/tenants", "test-admin-token",
                Map.of("slug", "campus-" + n, "name", "Campus " + n, "domains", List.of(d)));
        assertThat(r.status()).isEqualTo(201);
        return d;
    }

    private record Session(String accessToken, String refreshToken, String userId) {}

    private Session signIn(String email) {
        assertThat(api.post("/api/v1/auth/otp/request", null, Map.of("email", email)).status()).isEqualTo(202);
        Resp r = api.post("/api/v1/auth/otp/verify", null, Map.of("email", email, "code", otp.codeFor(email)));
        assertThat(r.status()).isEqualTo(200);
        @SuppressWarnings("unchecked") Map<String, Object> user = (Map<String, Object>) r.map().get("user");
        return new Session(r.str("accessToken"), r.str("refreshToken"), String.valueOf(user.get("id")));
    }

    private Session user(String name) {
        return signIn(name + SEQ.incrementAndGet() + "@" + domain);
    }

    /** Campus (Electronic City) to the airport, departing within a 2-hour window. */
    private String airportTrip(Session s, int seats, int bags) {
        Map<String, Object> body = new HashMap<>();
        body.put("originLat", 12.8448); body.put("originLng", 77.6630); body.put("originLabel", "Campus");
        body.put("destLat", 13.1989); body.put("destLng", 77.7068); body.put("destLabel", "Airport");
        body.put("departEarliest", DEPART.toString());
        body.put("departLatest", DEPART.plus(2, ChronoUnit.HOURS).toString());
        body.put("seats", seats); body.put("bags", bags); body.put("womenOnly", false);
        Resp r = api.post("/api/v1/trips", s.accessToken(), body);
        assertThat(r.status()).isEqualTo(201);
        return r.str("id");
    }

    private String createGroup(Session s, String tripId) {
        Resp r = api.post("/api/v1/groups", s.accessToken(), Map.of("tripId", tripId));
        assertThat(r.status()).isEqualTo(201);
        @SuppressWarnings("unchecked") Map<String, Object> group = (Map<String, Object>) r.map().get("group");
        return String.valueOf(group.get("id"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> groupOf(Resp detail) {
        return (Map<String, Object>) detail.map().get("group");
    }

    // ------------------------------------------------------------------ tests

    @Test
    void requestsWithoutATokenAreRejected() {
        assertThat(api.get("/api/v1/trips/mine", null).status()).isEqualTo(401);
        assertThat(api.get("/api/v1/me", "not-a-jwt").status()).isEqualTo(401);
    }

    @Test
    void unknownDomainsCannotSignIn() {
        assertThat(api.post("/api/v1/auth/otp/request", null, Map.of("email", "x@nowhere.example")).status()).isEqualTo(400);
    }

    @Test
    void signInCreatesTheUserInTheTenantOwningTheDomain() {
        Session s = user("asha");
        Resp me = api.get("/api/v1/me", s.accessToken());
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.str("email")).endsWith("@" + domain);

        Resp tenant = api.get("/api/v1/tenants/current", s.accessToken());
        assertThat(tenant.status()).isEqualTo(200);
        assertThat(tenant.map().get("domains")).isEqualTo(List.of(domain));
    }

    @Test
    void wrongCodesAreLimitedAndTheCorrectCodeStopsWorkingAfterFiveFailures() {
        String email = "eve" + SEQ.incrementAndGet() + "@" + domain;
        api.post("/api/v1/auth/otp/request", null, Map.of("email", email));
        String real = otp.codeFor(email);
        String wrong = real.equals("000000") ? "111111" : "000000";

        for (int i = 0; i < 5; i++) {
            assertThat(api.post("/api/v1/auth/otp/verify", null, Map.of("email", email, "code", wrong)).status()).isEqualTo(401);
        }
        assertThat(api.post("/api/v1/auth/otp/verify", null, Map.of("email", email, "code", real)).status()).isEqualTo(401);
    }

    @Test
    void refreshTokensRotateAndReuseRevokesTheWholeFamily() {
        Session s = user("ravi");
        Resp first = api.post("/api/v1/auth/refresh", null, Map.of("refreshToken", s.refreshToken()));
        assertThat(first.status()).isEqualTo(200);
        String rotated = first.str("refreshToken");

        // Replaying the old token looks like theft: it fails and kills the rotated one too.
        assertThat(api.post("/api/v1/auth/refresh", null, Map.of("refreshToken", s.refreshToken())).status()).isEqualTo(401);
        assertThat(api.post("/api/v1/auth/refresh", null, Map.of("refreshToken", rotated)).status()).isEqualTo(401);
    }

    @Test
    void membersCanCreateFindJoinAndLeaveGroups() {
        Session alice = user("alice");
        Session bob = user("bob");
        String aliceTrip = airportTrip(alice, 1, 1);
        String bobTrip = airportTrip(bob, 1, 1);
        String groupId = createGroup(alice, aliceTrip);

        Resp suggestions = api.get("/api/v1/groups/suggestions?tripId=" + bobTrip, bob.accessToken());
        assertThat(suggestions.status()).isEqualTo(200);
        assertThat(suggestions.list()).extracting(g -> g.get("id")).contains(groupId);

        Resp joined = api.post("/api/v1/groups/" + groupId + "/join", bob.accessToken(), Map.of("tripId", bobTrip));
        assertThat(joined.status()).isEqualTo(200);
        assertThat(groupOf(joined).get("status")).isEqualTo("FORMING");
        assertThat(groupOf(joined).get("seatsTaken")).isEqualTo(2);
        assertThat((List<?>) joined.map().get("members")).hasSize(2);

        // The same trip cannot be used twice.
        assertThat(api.post("/api/v1/groups/" + groupId + "/join", bob.accessToken(), Map.of("tripId", bobTrip)).status())
                .isEqualTo(409);

        Resp left = api.post("/api/v1/groups/" + groupId + "/leave", bob.accessToken(), null);
        assertThat(left.status()).isEqualTo(200);
        assertThat(left.str("status")).isEqualTo("OPEN");
        assertThat(left.map().get("seatsTaken")).isEqualTo(1);

        // Bob's trip is back in the pool and can start its own group.
        assertThat(api.post("/api/v1/groups", bob.accessToken(), Map.of("tripId", bobTrip)).status()).isEqualTo(201);
    }

    @Test
    void otherTenantsCannotSeeOrJoinAGroup() {
        Session alice = user("alice");
        String groupId = createGroup(alice, airportTrip(alice, 1, 1));

        domain = newTenant();                       // a different organization
        Session mallory = user("mallory");
        String malloryTrip = airportTrip(mallory, 1, 1);

        assertThat(api.get("/api/v1/groups/" + groupId, mallory.accessToken()).status()).isEqualTo(404);
        assertThat(api.post("/api/v1/groups/" + groupId + "/join", mallory.accessToken(), Map.of("tripId", malloryTrip)).status())
                .isEqualTo(404);
        assertThat(api.get("/api/v1/groups/suggestions?tripId=" + malloryTrip, mallory.accessToken()).list())
                .extracting(g -> g.get("id")).doesNotContain(groupId);
    }

    @Test
    void sixPeopleRacingForTheLastSeatProduceExactlyOneWinner() throws Exception {
        Session owner = user("owner");
        String groupId = createGroup(owner, airportTrip(owner, 3, 0));   // 3 of 4 seats taken

        List<Session> racers = new ArrayList<>();
        List<String> racerTrips = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Session s = user("racer");
            racers.add(s);
            racerTrips.add(airportTrip(s, 1, 0));
        }

        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Session s = racers.get(i);
            String trip = racerTrips.get(i);
            results.add(pool.submit(() -> {
                start.await();
                return api.post("/api/v1/groups/" + groupId + "/join", s.accessToken(), Map.of("tripId", trip)).status();
            }));
        }
        start.countDown();
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> f : results) statuses.add(f.get(30, TimeUnit.SECONDS));
        pool.shutdown();

        assertThat(statuses).filteredOn(s -> s == 200).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == 409).hasSize(5);

        Resp detail = api.get("/api/v1/groups/" + groupId, owner.accessToken());
        assertThat(groupOf(detail).get("seatsTaken")).isEqualTo(4);
        assertThat((List<?>) detail.map().get("members")).hasSize(2);
    }

    @Test
    void chatIsPersistedMembersOnlyAndPushedOverWebSocket() throws Exception {
        Session alice = user("alice");
        Session bob = user("bob");
        Session outsider = user("carol");
        String groupId = createGroup(alice, airportTrip(alice, 1, 1));
        api.post("/api/v1/groups/" + groupId + "/join", bob.accessToken(), Map.of("tripId", airportTrip(bob, 1, 1)));

        // Alice listens on the group topic over STOMP.
        WebSocketStompClient stomp = new WebSocketStompClient(new StandardWebSocketClient());
        stomp.setMessageConverter(new JacksonJsonMessageConverter());
        StompHeaders connect = new StompHeaders();
        connect.add("Authorization", "Bearer " + alice.accessToken());
        String wsUrl = "ws://localhost:" + env.getProperty("local.server.port") + "/ws";
        StompSession session = stomp.connectAsync(wsUrl, new WebSocketHttpHeaders(), connect, new StompSessionHandlerAdapter() {})
                .get(10, TimeUnit.SECONDS);

        CompletableFuture<Map<String, Object>> received = new CompletableFuture<>();
        session.subscribe("/topic/groups/" + groupId, new StompFrameHandler() {
            @Override public Type getPayloadType(StompHeaders headers) { return Map.class; }
            @SuppressWarnings("unchecked")
            @Override public void handleFrame(StompHeaders headers, Object payload) { received.complete((Map<String, Object>) payload); }
        });
        Thread.sleep(300); // let the SUBSCRIBE frame reach the broker

        Resp sent = api.post("/api/v1/groups/" + groupId + "/messages", bob.accessToken(), Map.of("body", "Leaving at 5, meet at gate 2?"));
        assertThat(sent.status()).isEqualTo(201);

        Map<String, Object> pushed = received.get(10, TimeUnit.SECONDS);
        assertThat(pushed.get("body")).isEqualTo("Leaving at 5, meet at gate 2?");
        assertThat(pushed.get("userId")).isEqualTo(bob.userId());
        session.disconnect();

        Resp history = api.get("/api/v1/groups/" + groupId + "/messages", alice.accessToken());
        assertThat(history.list()).extracting(m -> m.get("body")).containsExactly("Leaving at 5, meet at gate 2?");

        long lastId = ((Number) history.list().get(0).get("id")).longValue();
        assertThat(api.get("/api/v1/groups/" + groupId + "/messages?afterId=" + lastId, alice.accessToken()).list()).isEmpty();

        assertThat(api.get("/api/v1/groups/" + groupId + "/messages", outsider.accessToken()).status()).isEqualTo(404);
        assertThat(api.post("/api/v1/groups/" + groupId + "/messages", outsider.accessToken(), Map.of("body", "hi")).status())
                .isEqualTo(404);
    }
}
