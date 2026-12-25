package com.ridepool.trip;

import com.ridepool.matching.Partitioner;
import com.ridepool.outbox.OutboxEvent;

/** Outbox events about trips. created/released carry a partition key so they reach the right matcher. */
public final class TripEvents {

    private TripEvents() {}

    public static OutboxEvent created(TripRequest t) {
        return withKey(t, "trip.created");
    }

    /** The trip is back in the pool (e.g. its group expired) and should be matched again. */
    public static OutboxEvent released(TripRequest t) {
        return withKey(t, "trip.released");
    }

    public static OutboxEvent cancelled(TripRequest t) {
        return new OutboxEvent(t.getTenantId(), "trip", t.getId(), "trip.cancelled", payload(t));
    }

    public static OutboxEvent expired(TripRequest t) {
        return new OutboxEvent(t.getTenantId(), "trip", t.getId(), "trip.expired", payload(t));
    }

    private static OutboxEvent withKey(TripRequest t, String type) {
        return new OutboxEvent(t.getTenantId(), "trip", t.getId(), type, payload(t),
                Partitioner.partitionKey(t.getTenantId(), t.getDestLat(), t.getDestLng()));
    }

    private static String payload(TripRequest t) {
        return "{\"tripId\":\"" + t.getId() + "\",\"userId\":\"" + t.getUserId() + "\"}";
    }
}
