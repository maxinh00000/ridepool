package com.ridepool.trip;

import com.ridepool.common.NotFoundException;
import com.ridepool.common.TenantContext;
import com.ridepool.matching.GeoPoint;
import com.ridepool.matching.TimeWindow;
import com.ridepool.outbox.OutboxEvent;
import com.ridepool.outbox.OutboxRepository;
import com.ridepool.trip.TripDtos.CreateTripRequest;
import com.ridepool.trip.TripDtos.TripResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TripService {

    static final Duration MAX_WINDOW = Duration.ofHours(6);
    static final Duration MAX_ADVANCE = Duration.ofDays(60);
    static final Duration CLOCK_SKEW = Duration.ofMinutes(5);

    private final TripRequestRepository trips;
    private final OutboxRepository outbox;
    private final Clock clock;

    public TripService(TripRequestRepository trips, OutboxRepository outbox, Clock clock) {
        this.trips = trips;
        this.outbox = outbox;
        this.clock = clock;
    }

    /**
     * Saves the trip and its "trip.created" outbox event in ONE transaction: either both exist or
     * neither does. The outbox relay then hands the event to the matching workers.
     */
    @Transactional
    public TripResponse create(CreateTripRequest req) {
        UUID tenantId = TenantContext.tenantId();
        UUID userId = TenantContext.userId();

        TimeWindow window = new TimeWindow(req.departEarliest(), req.departLatest());
        validateWindow(window);

        TripRequest trip = new TripRequest(tenantId, userId,
                new GeoPoint(req.originLat(), req.originLng()), req.originLabel(),
                new GeoPoint(req.destLat(), req.destLng()), req.destLabel(),
                window, req.seats(), req.bags(), req.womenOnly());
        trips.save(trip);

        outbox.save(new OutboxEvent(tenantId, "trip", trip.getId(), "trip.created",
                "{\"tripId\":\"" + trip.getId() + "\",\"userId\":\"" + userId + "\"}"));
        return TripResponse.from(trip);
    }

    @Transactional(readOnly = true)
    public List<TripResponse> mine() {
        return trips.findByTenantIdAndUserIdOrderByDepartEarliestDesc(TenantContext.tenantId(), TenantContext.userId())
                .stream().map(TripResponse::from).toList();
    }

    @Transactional
    public TripResponse cancel(UUID tripId) {
        UUID tenantId = TenantContext.tenantId();
        TripRequest trip = trips.findByIdAndTenantIdAndUserId(tripId, tenantId, TenantContext.userId())
                .orElseThrow(() -> new NotFoundException("Trip " + tripId + " not found"));
        trip.cancel();
        outbox.save(new OutboxEvent(tenantId, "trip", trip.getId(), "trip.cancelled",
                "{\"tripId\":\"" + trip.getId() + "\"}"));
        return TripResponse.from(trip);
    }

    void validateWindow(TimeWindow window) {
        Instant now = clock.instant();
        if (window.earliest().isBefore(now.minus(CLOCK_SKEW))) {
            throw new IllegalArgumentException("Departure window must be in the future");
        }
        if (window.earliest().isAfter(now.plus(MAX_ADVANCE))) {
            throw new IllegalArgumentException("Trips can be planned at most " + MAX_ADVANCE.toDays() + " days ahead");
        }
        if (window.length().compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException("Departure window can be at most " + MAX_WINDOW.toHours() + " hours");
        }
    }
}
