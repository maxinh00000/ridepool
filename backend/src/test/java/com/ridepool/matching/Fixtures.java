package com.ridepool.matching;

import java.time.Instant;
import java.util.UUID;

/** Real Bengaluru coordinates so the tests read like real trips. */
final class Fixtures {

    static final GeoPoint CAMPUS = new GeoPoint(12.8448, 77.6630);       // Electronic City
    static final GeoPoint CAMPUS_GATE_2 = new GeoPoint(12.8460, 77.6645);
    static final GeoPoint AIRPORT_T1 = new GeoPoint(13.1989, 77.7068);
    static final GeoPoint AIRPORT_T2 = new GeoPoint(13.2000, 77.7100);
    static final GeoPoint MAJESTIC = new GeoPoint(12.9767, 77.5713);     // city railway station

    static final Instant DAY = Instant.parse("2027-01-20T00:00:00Z");

    private Fixtures() {}

    static TimeWindow window(int startHourUtc, int startMin, int endHourUtc, int endMin) {
        return new TimeWindow(DAY.plusSeconds(startHourUtc * 3600L + startMin * 60L),
                DAY.plusSeconds(endHourUtc * 3600L + endMin * 60L));
    }

    static TripCandidate trip(String name, GeoPoint origin, GeoPoint dest, TimeWindow w, int seats, int bags) {
        return new TripCandidate(UUID.nameUUIDFromBytes(name.getBytes()), origin, dest, w, seats, bags, false);
    }

    static TripCandidate toAirport(String name, int startHour, int endHour) {
        return trip(name, CAMPUS, AIRPORT_T1, window(startHour, 0, endHour, 0), 1, 1);
    }
}
