package com.ridepool.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridepool.it.ApiClient.Resp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;

/** Fare split end to end: profile, record, split by seats, UPI link, mark paid, correct, permissions. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestInfra.class)
class FareIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger(5000);
    private static final Instant DEPART = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS);

    @Autowired Environment env;
    @Autowired TestInfra.CapturingOtpSender otp;

    ApiClient api;
    String domain;

    private record Session(String token, String userId) {}

    @BeforeEach
    void setUp() {
        api = new ApiClient(Integer.parseInt(env.getProperty("local.server.port")));
        domain = newTenant();
    }

    private String newTenant() {
        int n = SEQ.incrementAndGet();
        String d = "fare" + n + ".edu";
        assertThat(api.postAdmin("/api/v1/admin/tenants", "test-admin-token",
                Map.of("slug", "fare-" + n, "name", "Fare " + n, "domains", List.of(d))).status()).isEqualTo(201);
        return d;
    }

    private Session user(String name, String inDomain) {
        String email = name.toLowerCase() + SEQ.incrementAndGet() + "@" + inDomain;
        api.post("/api/v1/auth/otp/request", null, Map.of("email", email));
        Resp r = api.post("/api/v1/auth/otp/verify", null,
                Map.of("email", email, "code", otp.codeFor(email), "displayName", name));
        assertThat(r.status()).isEqualTo(200);
        @SuppressWarnings("unchecked") Map<String, Object> u = (Map<String, Object>) r.map().get("user");
        return new Session(r.str("accessToken"), String.valueOf(u.get("id")));
    }

    private String trip(Session s, int seats) {
        Map<String, Object> b = new HashMap<>();
        b.put("originLat", 12.8448); b.put("originLng", 77.6630); b.put("originLabel", "Campus");
        b.put("destLat", 13.1989); b.put("destLng", 77.7068); b.put("destLabel", "Airport");
        b.put("departEarliest", DEPART.toString());
        b.put("departLatest", DEPART.plus(2, ChronoUnit.HOURS).toString());
        b.put("seats", seats); b.put("bags", 1); b.put("womenOnly", false);
        Resp r = api.post("/api/v1/trips", s.token(), b);
        assertThat(r.status()).isEqualTo(201);
        return r.str("id");
    }

    /** A (1 seat), B (2 seats), C (1 seat) in a LOCKED group. */
    private String lockedGroup(Session a, Session b, Session c) {
        Resp created = api.post("/api/v1/groups", a.token(), Map.of("tripId", trip(a, 1)));
        @SuppressWarnings("unchecked") String groupId = String.valueOf(((Map<String, Object>) created.map().get("group")).get("id"));
        assertThat(api.post("/api/v1/groups/" + groupId + "/join", b.token(), Map.of("tripId", trip(b, 2))).status()).isEqualTo(200);
        assertThat(api.post("/api/v1/groups/" + groupId + "/join", c.token(), Map.of("tripId", trip(c, 1))).status()).isEqualTo(200);
        for (Session s : List.of(a, b, c)) {
            assertThat(api.post("/api/v1/groups/" + groupId + "/confirm", s.token(), null).status()).isEqualTo(200);
        }
        return groupId;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> shareOf(Resp fare, String userId) {
        return ((List<Map<String, Object>>) fare.map().get("shares")).stream()
                .filter(s -> userId.equals(s.get("userId"))).findFirst().orElseThrow();
    }

    private static long amount(Resp fare, String userId) {
        return ((Number) shareOf(fare, userId).get("amountPaise")).longValue();
    }

    @Test
    void profileValidatesPhoneAndUpiId() {
        Session a = user("Asha", domain);
        assertThat(api.patch("/api/v1/me", a.token(), Map.of("upiId", "not a upi")).status()).isEqualTo(400);
        assertThat(api.patch("/api/v1/me", a.token(), Map.of("upiId", "asha@ok&am=1")).status()).isEqualTo(400);
        assertThat(api.patch("/api/v1/me", a.token(), Map.of("phone", "12345")).status()).isEqualTo(400);

        Resp ok = api.patch("/api/v1/me", a.token(), Map.of("upiId", "asha@okaxis", "phone", "+91 98000 00001"));
        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.str("upiId")).isEqualTo("asha@okaxis");
        assertThat(api.get("/api/v1/me", a.token()).str("phone")).isEqualTo("+91 98000 00001");

        assertThat(api.patch("/api/v1/me", a.token(), Map.of("upiId", "")).map().get("upiId")).isNull();   // cleared
    }

    @Test
    void theBookerRecordsTheFareAndEveryoneOwesTheirSeatShare() {
        Session a = user("Asha", domain), b = user("Ravi", domain), c = user("Meera", domain);
        String groupId = lockedGroup(a, b, c);
        String fare = "/api/v1/groups/" + groupId + "/fare";

        assertThat(api.get(fare, a.token()).status()).as("no fare yet").isEqualTo(404);
        assertThat(api.post(fare, a.token(), Map.of("totalPaise", 100001)).status()).as("needs a UPI ID").isEqualTo(400);
        api.patch("/api/v1/me", a.token(), Map.of("upiId", "asha@okaxis"));
        assertThat(api.post(fare, a.token(), Map.of("totalPaise", 0)).status()).isEqualTo(400);

        // Rs 1000.01 over 4 seats: A 1 seat, B 2 seats, C 1 seat. The odd paisa goes to B (largest fraction).
        Resp recorded = api.post(fare, a.token(), Map.of("totalPaise", 100001));
        assertThat(recorded.status()).isEqualTo(201);
        assertThat(amount(recorded, a.userId())).isEqualTo(25000);
        assertThat(amount(recorded, b.userId())).isEqualTo(50001);
        assertThat(amount(recorded, c.userId())).isEqualTo(25000);
        assertThat(shareOf(recorded, a.userId()).get("paid")).as("payer's own share").isEqualTo(true);
        assertThat(recorded.map().get("myPayLink")).as("the payer pays nobody").isNull();

        @SuppressWarnings("unchecked") Map<String, Object> group = (Map<String, Object>) api.get("/api/v1/groups/" + groupId, b.token()).map().get("group");
        assertThat(group.get("status")).isEqualTo("BOOKED");
        assertThat(api.post(fare, b.token(), Map.of("totalPaise", 90000)).status()).as("only one booking").isEqualTo(409);

        Resp asB = api.get(fare, b.token());
        assertThat(asB.str("myPayLink")).isEqualTo("upi://pay?pa=asha@okaxis&pn=Asha&am=500.01&cu=INR&tn=RidePool%3A%20Airport");
        @SuppressWarnings("unchecked") Map<String, Object> payer = (Map<String, Object>) asB.map().get("payer");
        assertThat(payer.get("upiId")).isEqualTo("asha@okaxis");
        assertThat(asB.map().get("canCorrect")).isEqualTo(false);

        // Permissions: riders mark only themselves; the payer can mark anyone.
        assertThat(api.post(fare + "/shares/" + c.userId() + "/paid", b.token(), null).status()).isEqualTo(403);
        assertThat(api.put(fare, b.token(), Map.of("totalPaise", 1000)).status()).isEqualTo(403);
        Resp cPaid = api.post(fare + "/shares/" + c.userId() + "/paid", c.token(), null);
        assertThat(shareOf(cPaid, c.userId()).get("paid")).isEqualTo(true);
        assertThat(cPaid.map().get("myPayLink")).isNull();

        // Once someone has paid, the fare is frozen; the payer can undo a payment that never arrived.
        assertThat(api.put(fare, a.token(), Map.of("totalPaise", 80000)).status()).isEqualTo(409);
        assertThat(shareOf(api.delete(fare + "/shares/" + c.userId() + "/paid", a.token()), c.userId()).get("paid")).isEqualTo(false);
        Resp corrected = api.put(fare, a.token(), Map.of("totalPaise", 80000));
        assertThat(corrected.status()).isEqualTo(200);
        assertThat(amount(corrected, b.userId())).isEqualTo(40000);
        assertThat(corrected.map().get("settled")).isEqualTo(false);

        api.post(fare + "/shares/" + b.userId() + "/paid", a.token(), null);
        Resp done = api.post(fare + "/shares/" + c.userId() + "/paid", c.token(), null);
        assertThat(done.map().get("settled")).isEqualTo(true);
    }

    @Test
    void outsidersCannotSeeOrTouchTheFare() {
        Session a = user("Asha", domain), b = user("Ravi", domain), c = user("Meera", domain);
        String groupId = lockedGroup(a, b, c);
        api.patch("/api/v1/me", a.token(), Map.of("upiId", "asha@okaxis"));
        api.post("/api/v1/groups/" + groupId + "/fare", a.token(), Map.of("totalPaise", 60000));

        Session sameCampus = user("Dev", domain);
        Session otherCampus = user("Eve", newTenant());
        for (Session outsider : List.of(sameCampus, otherCampus)) {
            assertThat(api.get("/api/v1/groups/" + groupId + "/fare", outsider.token()).status()).isEqualTo(404);
            assertThat(api.post("/api/v1/groups/" + groupId + "/fare/shares/" + b.userId() + "/paid", outsider.token(), null).status()).isEqualTo(404);
        }
    }
}
