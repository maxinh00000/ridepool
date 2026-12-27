package com.ridepool.matching;

import com.ridepool.group.GroupService;
import com.ridepool.group.RideGroup;
import com.ridepool.group.RideGroupRepository;
import com.ridepool.safety.BlockRepository;
import com.ridepool.trip.TripRequest;
import com.ridepool.trip.TripRequestRepository;
import com.ridepool.trip.TripStatus;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Automatic matching for one trip (docs/DESIGN.md section 8). Idempotent: delivering the same
 * event twice, or for a trip that was cancelled or already grouped meanwhile, does nothing.
 *
 * <ol>
 *   <li>Join the best-scoring open group the trip fits.</li>
 *   <li>Otherwise lock nearby PENDING trips (SKIP LOCKED), run the greedy grouper on them plus this
 *       trip, and create a new group if this trip ends up with at least one partner.</li>
 *   <li>Otherwise leave it PENDING: a later trip will find it as a candidate.</li>
 * </ol>
 */
@Service
public class MatchingService {

    public enum Outcome { SKIPPED, JOINED_EXISTING, CREATED_GROUP, NO_MATCH }

    private final TripRequestRepository trips;
    private final RideGroupRepository groups;
    private final GroupService groupService;
    private final MatchScorer scorer;
    private final GreedyGrouper grouper;
    private final BlockRepository blocks;

    public MatchingService(TripRequestRepository trips, RideGroupRepository groups, GroupService groupService,
                           MatchScorer scorer, BlockRepository blocks) {
        this.trips = trips;
        this.groups = groups;
        this.groupService = groupService;
        this.scorer = scorer;
        this.blocks = blocks;
        this.grouper = new GreedyGrouper(scorer);
    }

    @Transactional
    public Outcome match(UUID tripId) {
        // Read without a lock first: lock order is always group -> trip, so we must not hold the
        // trip lock while waiting for a group lock.
        Optional<TripRequest> snapshot = trips.findById(tripId);
        if (snapshot.isEmpty() || snapshot.get().getStatus() != TripStatus.PENDING) return Outcome.SKIPPED;
        TripRequest peek = snapshot.get();

        // 1. Best existing open group.
        List<RideGroup> ranked = groupService.scoreOpenGroups(peek).entrySet().stream()
                .sorted(Map.Entry.<RideGroup, Double>comparingByValue().reversed())
                .map(Map.Entry::getKey)
                .toList();
        // Only the best group is tried: once we hold its lock and the trip lock, locking a second
        // group would break the group -> trip lock order. Scoring already checked fit, so a failure
        // here means a concurrent change; we fall through to forming a new group instead.
        if (!ranked.isEmpty()) {
            RideGroup best = ranked.get(0);
            RideGroup group = groups.findForUpdate(best.getId(), best.getTenantId()).orElse(null);    // lock 1
            TripRequest trip = trips.findByIdForUpdate(tripId).orElse(null);                         // lock 2
            if (trip == null || trip.getStatus() != TripStatus.PENDING) return Outcome.SKIPPED;
            if (group != null && group.getStatus().acceptsMembers()) {
                try {
                    groupService.addLockedTrip(group, trip, GroupService.SYSTEM);
                    return Outcome.JOINED_EXISTING;
                } catch (IllegalStateException doesNotFitAnymore) {
                    // filled up or its window shrank since we scored it
                }
            }
        }

        // 2. Form a new group with nearby pending trips.
        TripRequest trip = trips.findByIdForUpdate(tripId).orElse(null);
        if (trip == null || trip.getStatus() != TripStatus.PENDING) return Outcome.SKIPPED;

        MatchingConfig cfg = scorer.config();
        TimeWindow w = trip.window();
        List<TripRequest> nearby = trips.lockCandidates(trip.getTenantId(), trip.getId(), trip.isWomenOnly(),
                trip.getDestLat(), trip.getDestLng(), cfg.destRadiusM(),
                trip.getOriginLat(), trip.getOriginLng(), cfg.originRadiusM(),
                w.earliest(), w.latest());
        if (nearby.isEmpty()) return Outcome.NO_MATCH;

        List<TripCandidate> pool = new ArrayList<>();
        pool.add(trip.toCandidate());
        nearby.forEach(t -> pool.add(t.toCandidate()));

        Map<UUID, TripRequest> byId = nearby.stream().collect(Collectors.toMap(TripRequest::getId, Function.identity()));
        byId.put(trip.getId(), trip);

        // Riders who blocked each other never share a cab: one query for the whole candidate set.
        Map<UUID, UUID> riderOf = byId.values().stream().collect(Collectors.toMap(TripRequest::getId, TripRequest::getUserId));
        var blockedPairs = blocks.pairsAmong(riderOf.values().stream().distinct().toList());
        Optional<List<TripCandidate>> mine = grouper.group(pool, (a, b) ->
                        !blockedPairs.isEmpty() && blockedPairs.contains(BlockRepository.pair(riderOf.get(a.id()), riderOf.get(b.id()))))
                .groups().stream()
                .filter(g -> g.stream().anyMatch(c -> c.id().equals(tripId)))
                .findFirst();
        if (mine.isEmpty()) return Outcome.NO_MATCH;

        List<TripRequest> members = mine.get().stream()
                .map(c -> byId.get(c.id()))
                .sorted(Comparator.comparing(TripRequest::getDepartEarliest).thenComparing(TripRequest::getId))
                .toList();
        groupService.newGroupWith(members, GroupService.SYSTEM);
        return Outcome.CREATED_GROUP;
    }
}
