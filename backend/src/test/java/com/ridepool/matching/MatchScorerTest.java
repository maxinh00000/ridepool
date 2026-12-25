package com.ridepool.matching;

import static com.ridepool.matching.Fixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MatchScorerTest {

    private final MatchScorer scorer = new MatchScorer(MatchingConfig.defaults());

    @Test
    void haversineDistanceCampusToAirportIsAbout40Km() {
        assertThat(CAMPUS.distanceMeters(AIRPORT_T1)).isCloseTo(39_500, within(2_000.0));
    }

    @Test
    void identicalTripsScoreOne() {
        TripCandidate a = toAirport("a", 11, 13);
        TripCandidate b = toAirport("b", 11, 13);
        assertThat(scorer.score(a, b)).hasValueCloseTo(1.0, within(1e-9));
    }

    @Test
    void nearbyTerminalsStillMatchButScoreLower() {
        TripCandidate a = toAirport("a", 11, 13);
        TripCandidate b = trip("b", CAMPUS_GATE_2, AIRPORT_T2, window(11, 0, 13, 0), 1, 1);
        assertThat(scorer.score(a, b)).isPresent();
        assertThat(scorer.score(a, b).getAsDouble()).isBetween(0.8, 0.99);
    }

    @Test
    void differentDestinationsNeverMatch() {
        TripCandidate a = toAirport("a", 11, 13);
        TripCandidate b = trip("b", CAMPUS, MAJESTIC, window(11, 0, 13, 0), 1, 1);
        assertThat(scorer.score(a, b)).isEmpty();
    }

    @Test
    void windowsOverlappingLessThan30MinutesNeverMatch() {
        TripCandidate a = toAirport("a", 11, 12);
        TripCandidate b = trip("b", CAMPUS, AIRPORT_T1, window(11, 40, 13, 0), 1, 1); // 20 min overlap
        assertThat(scorer.score(a, b)).isEmpty();
    }

    @Test
    void capacityAndLuggageAreHardConstraints() {
        TripCandidate threeSeats = trip("a", CAMPUS, AIRPORT_T1, window(11, 0, 13, 0), 3, 0);
        TripCandidate twoSeats = trip("b", CAMPUS, AIRPORT_T1, window(11, 0, 13, 0), 2, 0);
        assertThat(scorer.score(threeSeats, twoSeats)).isEmpty();

        TripCandidate threeBags = trip("c", CAMPUS, AIRPORT_T1, window(11, 0, 13, 0), 1, 3);
        TripCandidate twoBags = trip("d", CAMPUS, AIRPORT_T1, window(11, 0, 13, 0), 1, 2);
        assertThat(scorer.score(threeBags, twoBags)).isEmpty();
    }

    @Test
    void womenOnlyTripsOnlyMatchWomenOnlyTrips() {
        TripCandidate womenOnly = new TripCandidate(UUID.randomUUID(), CAMPUS, AIRPORT_T1, window(11, 0, 13, 0), 1, 1, true);
        TripCandidate open = toAirport("open", 11, 13);
        TripCandidate womenOnly2 = new TripCandidate(UUID.randomUUID(), CAMPUS, AIRPORT_T1, window(11, 0, 13, 0), 1, 1, true);

        assertThat(scorer.score(womenOnly, open)).isEmpty();
        assertThat(scorer.score(womenOnly, womenOnly2)).isPresent();
    }

    @Test
    void joinRequiresACommonWindowAcrossTheWholeGroup() {
        // a overlaps b, b overlaps c, but a and c share too little time.
        TripCandidate a = toAirport("a", 10, 12);
        TripCandidate b = toAirport("b", 11, 13);
        TripCandidate c = trip("c", CAMPUS, AIRPORT_T1, window(11, 50, 14, 0), 1, 1);
        assertThat(scorer.scoreJoin(List.of(a, b), c)).isEmpty();
    }
}
