package com.ridepool.fare;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ridepool.fare.FareSplitter.Rider;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class FareSplitterTest {

    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID(), d = UUID.randomUUID();

    @Test
    void evenFareSplitsEvenly() {
        Map<UUID, Long> s = FareSplitter.split(80000, List.of(new Rider(a, 1), new Rider(b, 1), new Rider(c, 1), new Rider(d, 1)));
        assertThat(s.values()).containsOnly(20000L);
    }

    @Test
    void leftoverPaiseGoToEarlierRidersAndTheSumIsExact() {
        Map<UUID, Long> s = FareSplitter.split(10000, List.of(new Rider(a, 1), new Rider(b, 1), new Rider(c, 1)));
        assertThat(s).containsEntry(a, 3334L).containsEntry(b, 3333L).containsEntry(c, 3333L);
    }

    @Test
    void sharesFollowSeats() {
        // Rs 600 for 3 seats: the two-seat rider pays twice as much.
        Map<UUID, Long> s = FareSplitter.split(60000, List.of(new Rider(a, 2), new Rider(b, 1)));
        assertThat(s).containsEntry(a, 40000L).containsEntry(b, 20000L);
    }

    @Test
    void leftoverGoesToTheLargestFractionFirst() {
        // 1001 paise over seats 2 and 1: exact shares 667.33 and 333.67 -> the 1-seat rider has the bigger fraction.
        Map<UUID, Long> s = FareSplitter.split(1001, List.of(new Rider(a, 2), new Rider(b, 1)));
        assertThat(s).containsEntry(a, 667L).containsEntry(b, 334L);
    }

    @Test
    void sharesAlwaysAddUpToTheTotal() {
        Random random = new Random(42);
        IntStream.range(0, 2000).forEach(i -> {
            long total = 100 + random.nextInt(2_000_000);
            List<Rider> riders = IntStream.range(0, 2 + random.nextInt(3))
                    .mapToObj(k -> new Rider(UUID.randomUUID(), 1 + random.nextInt(2))).toList();
            Map<UUID, Long> s = FareSplitter.split(total, riders);
            assertThat(s.values().stream().mapToLong(Long::longValue).sum()).isEqualTo(total);
            long min = s.values().stream().mapToLong(Long::longValue).min().orElseThrow();
            assertThat(min).isPositive();
        });
    }

    @Test
    void rejectsNonsense() {
        assertThatThrownBy(() -> FareSplitter.split(0, List.of(new Rider(a, 1)))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FareSplitter.split(100, List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void upiLinksAreWellFormed() {
        String link = UpiLink.pay("asha@okaxis", "Asha Rao", 64050, "RidePool: ride to Airport T1");
        assertThat(link).isEqualTo("upi://pay?pa=asha@okaxis&pn=Asha%20Rao&am=640.50&cu=INR&tn=RidePool%3A%20ride%20to%20Airport%20T1");
        assertThat(UpiLink.rupees(5)).isEqualTo("0.05");
        assertThat(UpiLink.rupees(100000)).isEqualTo("1000.00");
    }

    @Test
    void upiIdsAreValidated() {
        assertThat(UpiLink.isValidUpiId("asha.rao-1@okhdfcbank")).isTrue();
        assertThat(UpiLink.isValidUpiId("9876543210@ybl")).isTrue();
        assertThat(UpiLink.isValidUpiId("asha@")).isFalse();
        assertThat(UpiLink.isValidUpiId("asha@ok&am=1")).isFalse();     // no parameter injection
        assertThat(UpiLink.isValidUpiId("a b@okaxis")).isFalse();
        assertThatThrownBy(() -> UpiLink.pay("x&pa=evil@ybl", "X", 100, "n")).isInstanceOf(IllegalArgumentException.class);
    }
}
