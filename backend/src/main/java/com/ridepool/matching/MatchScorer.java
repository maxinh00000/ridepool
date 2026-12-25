package com.ridepool.matching;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Scores how well trips fit together. Pure logic, no I/O, so it is fully unit-testable.
 *
 * <p>Hard constraints (window overlap, distance radii, capacity, women-only) reject a pair outright.
 * Otherwise the score in [0, 1] is a weighted sum of time overlap, destination closeness and origin
 * closeness. See docs/DESIGN.md section 8.2.
 */
public class MatchScorer {

    static final double W_OVERLAP = 0.50;
    static final double W_DEST = 0.35;
    static final double W_ORIGIN = 0.15;

    private final MatchingConfig config;

    public MatchScorer(MatchingConfig config) {
        this.config = config;
    }

    public MatchingConfig config() {
        return config;
    }

    /** Pair score, or empty if the two trips can never share a ride. */
    public OptionalDouble score(TripCandidate a, TripCandidate b) {
        if (a.womenOnly() != b.womenOnly()) return OptionalDouble.empty();
        if (a.seats() + b.seats() > config.vehicleSeats()) return OptionalDouble.empty();
        if (a.bags() + b.bags() > config.vehicleBags()) return OptionalDouble.empty();

        Duration overlap = a.window().overlap(b.window());
        if (overlap.compareTo(config.minOverlap()) < 0) return OptionalDouble.empty();

        double destDist = a.destination().distanceMeters(b.destination());
        if (destDist > config.destRadiusM()) return OptionalDouble.empty();

        double originDist = a.origin().distanceMeters(b.origin());
        if (originDist > config.originRadiusM()) return OptionalDouble.empty();

        long shorter = Math.min(a.window().length().toSeconds(), b.window().length().toSeconds());
        double overlapRatio = shorter == 0 ? 1.0 : Math.min(1.0, (double) overlap.toSeconds() / shorter);
        double destCloseness = 1.0 - destDist / config.destRadiusM();
        double originCloseness = 1.0 - originDist / config.originRadiusM();

        return OptionalDouble.of(W_OVERLAP * overlapRatio + W_DEST * destCloseness + W_ORIGIN * originCloseness);
    }

    /**
     * Whether {@code candidate} can join {@code group}: capacity for the whole group, a common
     * window of at least minOverlap across everyone, and an acceptable pair score with every member.
     * Returns the weakest pair score (the group is only as good as its worst pairing).
     */
    public OptionalDouble scoreJoin(List<TripCandidate> group, TripCandidate candidate) {
        int seats = candidate.seats();
        int bags = candidate.bags();
        TimeWindow common = candidate.window();
        double worst = 1.0;

        for (TripCandidate member : group) {
            seats += member.seats();
            bags += member.bags();
            Optional<TimeWindow> next = common.intersect(member.window());
            if (next.isEmpty()) return OptionalDouble.empty();
            common = next.get();

            OptionalDouble pair = score(member, candidate);
            if (pair.isEmpty() || pair.getAsDouble() < config.scoreThreshold()) return OptionalDouble.empty();
            worst = Math.min(worst, pair.getAsDouble());
        }

        if (seats > config.vehicleSeats() || bags > config.vehicleBags()) return OptionalDouble.empty();
        if (common.length().compareTo(config.minOverlap()) < 0) return OptionalDouble.empty();
        return OptionalDouble.of(worst);
    }
}
