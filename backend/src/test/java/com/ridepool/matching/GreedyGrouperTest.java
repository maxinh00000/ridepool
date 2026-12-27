package com.ridepool.matching;

import static com.ridepool.matching.Fixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GreedyGrouperTest {

    private final GreedyGrouper grouper = new GreedyGrouper(new MatchScorer(MatchingConfig.defaults()));

    @Test
    void fillsCabsUpToFourSeats() {
        List<TripCandidate> trips = new ArrayList<>();
        for (int i = 0; i < 6; i++) trips.add(toAirport("t" + i, 11, 13));

        GreedyGrouper.Result result = grouper.group(trips);

        assertThat(result.groups()).hasSize(2);
        assertThat(result.groups().get(0)).hasSize(4);
        assertThat(result.groups().get(1)).hasSize(2);
        assertThat(result.unmatched()).isEmpty();
    }

    @Test
    void separatesDestinationsAndLeavesLonersUnmatched() {
        TripCandidate a1 = toAirport("a1", 11, 13);
        TripCandidate a2 = toAirport("a2", 11, 13);
        TripCandidate m1 = trip("m1", CAMPUS, MAJESTIC, window(11, 0, 13, 0), 1, 1);
        TripCandidate m2 = trip("m2", CAMPUS, MAJESTIC, window(12, 0, 14, 0), 1, 1);
        TripCandidate late = toAirport("late", 20, 22);

        GreedyGrouper.Result result = grouper.group(List.of(a1, m1, late, a2, m2));

        assertThat(result.groups()).hasSize(2);
        assertThat(result.groups()).anySatisfy(g -> assertThat(g).containsExactlyInAnyOrder(a1, a2));
        assertThat(result.groups()).anySatisfy(g -> assertThat(g).containsExactlyInAnyOrder(m1, m2));
        assertThat(result.unmatched()).containsExactly(late);
    }

    @Test
    void neverPutsATripInTwoGroups() {
        List<TripCandidate> trips = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            int start = 9 + (i % 6);
            trips.add(trip("t" + i, CAMPUS, i % 3 == 0 ? MAJESTIC : AIRPORT_T1,
                    window(start, 0, start + 2, 0), 1 + (i % 2), i % 3));
        }

        GreedyGrouper.Result result = grouper.group(trips);

        Set<UUID> seen = new HashSet<>();
        result.groups().forEach(g -> g.forEach(t -> assertThat(seen.add(t.id())).as("duplicate %s", t.id()).isTrue()));
        result.unmatched().forEach(t -> assertThat(seen.add(t.id())).isTrue());
        assertThat(seen).hasSize(trips.size());

        // Every group respects the cab's capacity.
        result.groups().forEach(g -> {
            assertThat(g.stream().mapToInt(TripCandidate::seats).sum()).isLessThanOrEqualTo(4);
            assertThat(g.stream().mapToInt(TripCandidate::bags).sum()).isLessThanOrEqualTo(4);
        });
    }

    @Test
    void tripsThatMustStayApartNeverShareAGroup() {
        TripCandidate asha = toAirport("asha", 11, 13);
        TripCandidate ravi = toAirport("ravi", 11, 13);
        TripCandidate kiran = toAirport("kiran", 11, 13);
        TripCandidate meera = toAirport("meera", 11, 13);
        // asha and ravi blocked each other; everyone else is compatible with everyone.
        Set<Set<UUID>> apart = Set.of(Set.of(asha.id(), ravi.id()));

        GreedyGrouper.Result result = grouper.group(List.of(asha, ravi, kiran, meera),
                (a, b) -> apart.contains(Set.of(a.id(), b.id())));

        result.groups().forEach(g -> assertThat(g.containsAll(List.of(asha, ravi))).as("a group with both").isFalse());
        // The cab fills with the others; one of the pair waits for the next compatible trip.
        assertThat(result.groups()).hasSize(1);
        assertThat(result.groups().get(0)).hasSize(3).contains(kiran, meera);
        assertThat(result.unmatched()).hasSize(1).containsAnyOf(asha, ravi);
    }
}
