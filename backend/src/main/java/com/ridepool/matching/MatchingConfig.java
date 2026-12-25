package com.ridepool.matching;

import java.time.Duration;

/**
 * Tunable matching parameters. Per-tenant overrides will come from tenant settings.
 *
 * @param originRadiusM    max distance between pickup points
 * @param destRadiusM      max distance between drop points
 * @param minOverlap       minimum common departure time for everyone in a group
 * @param vehicleSeats     passenger seats in a standard cab
 * @param vehicleBags      large bags that fit in the boot
 * @param scoreThreshold   pairs scoring below this are never grouped
 */
public record MatchingConfig(
        double originRadiusM,
        double destRadiusM,
        Duration minOverlap,
        int vehicleSeats,
        int vehicleBags,
        double scoreThreshold) {

    public static MatchingConfig defaults() {
        return new MatchingConfig(1_500, 5_000, Duration.ofMinutes(30), 4, 4, 0.55);
    }
}
