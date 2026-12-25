package com.ridepool.matching;

import java.util.UUID;

/** The matching engine's view of a trip request: only what scoring needs, no persistence. */
public record TripCandidate(
        UUID id,
        GeoPoint origin,
        GeoPoint destination,
        TimeWindow window,
        int seats,
        int bags,
        boolean womenOnly) {
}
