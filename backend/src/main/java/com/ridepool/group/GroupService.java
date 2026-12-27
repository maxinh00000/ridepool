package com.ridepool.group;

import com.ridepool.common.NotFoundException;
import com.ridepool.common.TenantContext;
import com.ridepool.group.GroupDtos.GroupDetail;
import com.ridepool.group.GroupDtos.GroupSummary;
import com.ridepool.group.GroupDtos.MemberView;
import com.ridepool.matching.MatchScorer;
import com.ridepool.matching.TimeWindow;
import com.ridepool.matching.TripCandidate;
import com.ridepool.outbox.OutboxEvent;
import com.ridepool.outbox.OutboxRepository;
import com.ridepool.safety.BlockRepository;
import com.ridepool.trip.TripEvents;
import com.ridepool.trip.TripRequest;
import com.ridepool.trip.TripRequestRepository;
import com.ridepool.trip.TripStatus;
import com.ridepool.user.AppUser;
import com.ridepool.user.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Group membership and lifecycle. Users (create / join / leave / confirm), the matching worker and
 * the deadline sweeper all go through the same core methods, so the rules live in one place.
 *
 * <p>Concurrency (docs/DESIGN.md section 8.4): changes to an existing group lock the group row
 * first, then trip rows. A consistent lock order prevents deadlocks; the group lock serialises
 * everyone racing for the same seats; UNIQUE(trip_request_id) in group_members is the final backstop.
 */
@Service
public class GroupService {

    static final int CAB_CAPACITY = 4;
    private static final EnumSet<GroupStatus> BROWSABLE = EnumSet.of(GroupStatus.OPEN, GroupStatus.FORMING);
    private static final EnumSet<GroupStatus> CONTACTS_VISIBLE = EnumSet.of(GroupStatus.LOCKED, GroupStatus.BOOKED, GroupStatus.COMPLETED);
    /** Actor recorded on events caused by the system rather than a user. */
    public static final UUID SYSTEM = new UUID(0, 0);

    private final RideGroupRepository groups;
    private final GroupMemberRepository members;
    private final TripRequestRepository trips;
    private final UserRepository users;
    private final OutboxRepository outbox;
    private final MatchScorer scorer;
    private final GroupProperties props;
    private final BlockRepository blocks;
    private final Clock clock;

    public GroupService(RideGroupRepository groups, GroupMemberRepository members, TripRequestRepository trips,
                        UserRepository users, OutboxRepository outbox, MatchScorer scorer, GroupProperties props,
                        BlockRepository blocks, Clock clock) {
        this.blocks = blocks;
        this.groups = groups;
        this.members = members;
        this.trips = trips;
        this.users = users;
        this.outbox = outbox;
        this.scorer = scorer;
        this.props = props;
        this.clock = clock;
    }

    // ================================================================== user operations

    @Transactional
    public GroupDetail createFromTrip(UUID tripId) {
        UUID tenantId = TenantContext.tenantId();
        UUID userId = TenantContext.userId();
        TripRequest trip = trips.findOwnForUpdate(tripId, tenantId, userId)
                .orElseThrow(() -> new NotFoundException("Trip " + tripId + " not found"));
        if (trip.getStatus() != TripStatus.PENDING) throw new IllegalStateException("Trip is already " + trip.getStatus());
        RideGroup group = newGroupWith(List.of(trip), userId);
        return detail(group, userId);
    }

    /** Open groups my trip could join, best match first. Scoring reuses the matching engine. */
    @Transactional(readOnly = true)
    public List<GroupSummary> suggestionsFor(UUID tripId) {
        UUID tenantId = TenantContext.tenantId();
        TripRequest trip = trips.findByIdAndTenantIdAndUserId(tripId, tenantId, TenantContext.userId())
                .orElseThrow(() -> new NotFoundException("Trip " + tripId + " not found"));
        if (trip.getStatus() != TripStatus.PENDING) return List.of();

        TripCandidate me = trip.toCandidate();
        return scoreOpenGroups(trip).entrySet().stream()
                .map(e -> GroupSummary.of(e.getKey(), round(e.getValue())))
                .sorted(Comparator.comparing(GroupSummary::matchScore).reversed())
                .toList();
    }

    @Transactional
    public GroupDetail join(UUID groupId, UUID tripId) {
        UUID tenantId = TenantContext.tenantId();
        UUID userId = TenantContext.userId();
        RideGroup group = groups.findForUpdate(groupId, tenantId)                       // lock 1: group
                .orElseThrow(() -> new NotFoundException("Group " + groupId + " not found"));
        TripRequest trip = trips.findOwnForUpdate(tripId, tenantId, userId)             // lock 2: trip
                .orElseThrow(() -> new NotFoundException("Trip " + tripId + " not found"));
        addLockedTrip(group, trip, userId);
        return detail(group, userId);
    }

    @Transactional
    public GroupSummary leave(UUID groupId) {
        UUID tenantId = TenantContext.tenantId();
        UUID userId = TenantContext.userId();
        RideGroup group = groups.findForUpdate(groupId, tenantId)
                .orElseThrow(() -> new NotFoundException("Group " + groupId + " not found"));
        GroupMember me = members.findByGroupAndUser(groupId, userId)
                .orElseThrow(() -> new NotFoundException("You are not in this group"));
        if (!group.getStatus().acceptsMembers()) {
            throw new IllegalStateException("Cannot leave a " + group.getStatus() + " group here");
        }
        TripRequest trip = trips.findByIdForUpdate(me.getTripRequestId()).orElseThrow();
        removeMember(group, me, trip);
        // Deliberately no trip.released event: the user chose to leave, so the worker should not
        // drop them straight back into a group. They can browse suggestions or rejoin manually.
        trip.release();
        afterMembershipShrank(group);
        event(group, "group.member_left", userId, userId);
        return GroupSummary.of(group, null);
    }

    /** Confirm my seat. When everyone has confirmed, the group locks and contact details are shared. */
    @Transactional
    public GroupDetail confirm(UUID groupId) {
        UUID tenantId = TenantContext.tenantId();
        UUID userId = TenantContext.userId();
        RideGroup group = groups.findForUpdate(groupId, tenantId)
                .orElseThrow(() -> new NotFoundException("Group " + groupId + " not found"));
        GroupMember me = members.findByGroupAndUser(groupId, userId)
                .orElseThrow(() -> new NotFoundException("Group " + groupId + " not found"));
        if (group.getStatus() != GroupStatus.FORMING) {
            throw new IllegalStateException("Only a FORMING group can be confirmed; this one is " + group.getStatus());
        }
        me.confirm(clock.instant());
        event(group, "group.member_confirmed", userId);

        List<GroupMember> all = members.findByGroup(groupId);
        if (all.size() >= 2 && all.stream().allMatch(GroupMember::isConfirmed)) {
            lock(group);
        }
        return detail(group, userId);
    }

    @Transactional(readOnly = true)
    public GroupDetail get(UUID groupId) {
        RideGroup group = requireMemberGroup(groupId);
        return detail(group, TenantContext.userId());
    }

    @Transactional(readOnly = true)
    public List<GroupSummary> mine() {
        List<UUID> ids = members.groupIdsOfUser(TenantContext.userId());
        if (ids.isEmpty()) return List.of();
        return groups.findByIdInAndTenantIdOrderByWindowStartDesc(ids, TenantContext.tenantId()).stream()
                .map(g -> GroupSummary.of(g, null)).toList();
    }

    /** Loads a group of the caller's tenant that the caller belongs to; 404 otherwise (no existence leak). */
    @Transactional(readOnly = true)
    public RideGroup requireMemberGroup(UUID groupId) {
        return requireMemberGroup(groupId, TenantContext.tenantId(), TenantContext.userId());
    }

    @Transactional(readOnly = true)
    public RideGroup requireMemberGroup(UUID groupId, UUID tenantId, UUID userId) {
        RideGroup group = groups.findByIdAndTenantId(groupId, tenantId)
                .orElseThrow(() -> new NotFoundException("Group " + groupId + " not found"));
        if (!members.isMember(groupId, userId)) throw new NotFoundException("Group " + groupId + " not found");
        return group;
    }

    // ================================================================== core (also used by the worker and sweeper)

    /** Open groups the trip fits, with their join score. */
    public Map<RideGroup, Double> scoreOpenGroups(TripRequest trip) {
        TimeWindow w = trip.window();
        List<RideGroup> nearby = groups
                .findTop50ByTenantIdAndStatusInAndWindowStartLessThanEqualAndWindowEndGreaterThanEqualOrderByWindowStartAsc(
                        trip.getTenantId(), BROWSABLE, w.latest(), w.earliest());
        if (nearby.isEmpty()) return Map.of();

        // One query for all members' trips of all candidate groups (no N+1).
        Map<UUID, List<TripRequest>> membersByGroup = trips.findByGroupIdIn(nearby.stream().map(RideGroup::getId).toList())
                .stream().collect(Collectors.groupingBy(TripRequest::getGroupId));
        // Groups with someone this rider blocked, or who blocked them, are not offered at all.
        Set<UUID> apart = blocks.keepApartFrom(trip.getUserId());

        TripCandidate me = trip.toCandidate();
        Map<RideGroup, Double> scored = new java.util.LinkedHashMap<>();
        for (RideGroup g : nearby) {
            List<TripRequest> memberTrips = membersByGroup.getOrDefault(g.getId(), List.of());
            if (memberTrips.stream().anyMatch(t -> t.getId().equals(me.id()) || apart.contains(t.getUserId()))) continue;
            List<TripCandidate> current = memberTrips.stream().map(TripRequest::toCandidate).toList();
            OptionalDouble s = scorer.scoreJoin(current, me);
            if (s.isPresent()) scored.put(g, s.getAsDouble());
        }
        return scored;
    }

    /** Creates a group from trips the caller has already locked, all PENDING and mutually compatible. */
    public RideGroup newGroupWith(List<TripRequest> lockedTrips, UUID actor) {
        TripRequest first = lockedTrips.get(0);
        RideGroup group = new RideGroup(first.getTenantId(), CAB_CAPACITY, first.getDestLabel());
        TimeWindow window = first.window();
        for (TripRequest t : lockedTrips.subList(1, lockedTrips.size())) {
            window = window.intersect(t.window())
                    .orElseThrow(() -> new IllegalStateException("Trips have no common departure window"));
        }
        group.setWindow(window);
        group.setDestination(first.destination());
        lockedTrips.forEach(t -> group.addSeats(t.getSeats()));
        if (lockedTrips.size() >= 2) {
            group.transitionTo(GroupStatus.FORMING);
            group.setConfirmDeadline(deadlineFor(group));
        }
        groups.save(group);

        for (TripRequest t : lockedTrips) {
            t.assignTo(group.getId());
            members.save(new GroupMember(group.getId(), t.getId(), t.getUserId()));
        }
        members.flush();   // surface a UNIQUE(trip_request_id) violation now, inside this transaction
        event(group, "group.created", actor);
        return group;
    }

    /** Adds a locked trip to a locked group, enforcing every membership rule. */
    public void addLockedTrip(RideGroup group, TripRequest trip, UUID actor) {
        if (!group.getStatus().acceptsMembers()) throw new IllegalStateException("Group is " + group.getStatus());
        if (members.isMember(group.getId(), trip.getUserId())) throw new IllegalStateException("You are already in this group");
        if (trip.getStatus() != TripStatus.PENDING) throw new IllegalStateException("Trip is already " + trip.getStatus());

        List<TripRequest> memberTrips = trips.findByGroupId(group.getId());
        Set<UUID> apart = blocks.keepApartFrom(trip.getUserId());
        if (memberTrips.stream().anyMatch(t -> apart.contains(t.getUserId()))) {
            // Deliberately vague: a blocked person must not learn who blocked them.
            throw new IllegalStateException("You can't join this group");
        }
        List<TripCandidate> current = memberTrips.stream().map(TripRequest::toCandidate).toList();
        if (scorer.scoreJoin(current, trip.toCandidate()).isEmpty()) {
            throw new IllegalStateException("Your trip does not fit this group (time, route, seats or bags)");
        }

        group.addSeats(trip.getSeats());   // throws if full
        group.setWindow(group.window().intersect(trip.window()).orElseThrow());
        Instant minDeadline = clock.instant().plus(props.minConfirmWindow());
        if (group.getStatus() == GroupStatus.OPEN) {
            group.transitionTo(GroupStatus.FORMING);
            group.setConfirmDeadline(deadlineFor(group));
        } else if (group.getConfirmDeadline() == null || group.getConfirmDeadline().isBefore(minDeadline)) {
            group.setConfirmDeadline(minDeadline);   // a late joiner still gets time to confirm
        }

        trip.assignTo(group.getId());
        members.saveAndFlush(new GroupMember(group.getId(), trip.getId(), trip.getUserId()));
        event(group, "group.member_joined", actor, trip.getUserId());
    }

    /**
     * Called by the sweeper on a locked FORMING group whose deadline has passed.
     * Members who did not confirm are assumed not to be travelling: their trips EXPIRE.
     * With 2+ confirmed members the group LOCKS; otherwise it EXPIRES and the confirmed member
     * (if any) goes back to the matching pool.
     */
    public void processDeadline(RideGroup group) {
        List<GroupMember> all = members.findByGroup(group.getId());
        Map<UUID, TripRequest> tripById = trips.findByGroupId(group.getId()).stream()
                .collect(Collectors.toMap(TripRequest::getId, Function.identity()));
        List<GroupMember> confirmed = all.stream().filter(GroupMember::isConfirmed).toList();

        for (GroupMember m : all) {
            if (m.isConfirmed()) continue;
            TripRequest t = lockTrip(tripById.get(m.getTripRequestId()));
            removeMember(group, m, t);
            t.expire();
            outbox.save(TripEvents.expired(t));
        }

        if (confirmed.size() >= 2) {
            List<TripRequest> staying = confirmed.stream().map(m -> tripById.get(m.getTripRequestId())).toList();
            group.setWindow(commonWindow(staying));
            lock(group);
        } else {
            for (GroupMember m : confirmed) {
                TripRequest t = lockTrip(tripById.get(m.getTripRequestId()));
                removeMember(group, m, t);
                t.release();
                outbox.save(TripEvents.released(t));   // back to the matching pool
            }
            group.setConfirmDeadline(null);
            group.transitionTo(GroupStatus.EXPIRED);
            event(group, "group.expired", SYSTEM);
        }
    }

    /**
     * Takes a suspended user out of a group that is still forming (docs/DESIGN.md section 13.2).
     * The group is locked first, then the trip, as everywhere else. Their trip is cancelled, not
     * released: it must not go back to matching. LOCKED and BOOKED groups are left alone, since the
     * ride is already arranged; the admin contacts those riders.
     *
     * @return true if the user was removed
     */
    public boolean removeSuspended(UUID groupId, UUID tenantId, UUID userId) {
        RideGroup group = groups.findForUpdate(groupId, tenantId).orElse(null);
        if (group == null || !group.getStatus().acceptsMembers()) return false;
        GroupMember m = members.findByGroupAndUser(groupId, userId).orElse(null);
        if (m == null) return false;
        TripRequest trip = trips.findByIdForUpdate(m.getTripRequestId()).orElseThrow();
        removeMember(group, m, trip);
        trip.release();
        trip.cancel();
        outbox.save(TripEvents.cancelled(trip));
        afterMembershipShrank(group);
        event(group, "group.member_left", SYSTEM, userId);
        return true;
    }

    // ================================================================== helpers

    private void lock(RideGroup group) {
        group.transitionTo(GroupStatus.LOCKED);
        group.setDepartAt(group.getWindowStart());
        group.setConfirmDeadline(null);
        event(group, "group.locked", SYSTEM);
    }

    private TripRequest lockTrip(TripRequest t) {
        return trips.findByIdForUpdate(t.getId()).orElseThrow();
    }

    private void removeMember(RideGroup group, GroupMember m, TripRequest trip) {
        members.delete(m);
        members.flush();
        group.removeSeats(trip.getSeats());
    }

    private void afterMembershipShrank(RideGroup group) {
        List<TripRequest> remaining = trips.findByGroupId(group.getId()).stream()
                .filter(t -> t.getStatus() == TripStatus.MATCHED).toList();
        if (remaining.isEmpty()) {
            group.setConfirmDeadline(null);
            group.transitionTo(GroupStatus.CANCELLED);
            return;
        }
        group.setWindow(commonWindow(remaining));   // it can only grow back
        if (remaining.size() == 1 && group.getStatus() == GroupStatus.FORMING) {
            group.setConfirmDeadline(null);
            group.transitionTo(GroupStatus.OPEN);
        }
    }

    private static TimeWindow commonWindow(List<TripRequest> ts) {
        TimeWindow w = ts.get(0).window();
        for (TripRequest t : ts.subList(1, ts.size())) w = w.intersect(t.window()).orElseThrow();
        return w;
    }

    /** min(now + confirmWindow, windowStart - confirmBeforeDepart), but never less than minConfirmWindow away. */
    Instant deadlineFor(RideGroup group) {
        Instant now = clock.instant();
        Instant byWindow = now.plus(props.confirmWindow());
        Instant beforeDepart = group.getWindowStart().minus(props.confirmBeforeDepart());
        Instant deadline = byWindow.isBefore(beforeDepart) ? byWindow : beforeDepart;
        Instant floor = now.plus(props.minConfirmWindow());
        return deadline.isBefore(floor) ? floor : deadline;
    }

    private GroupDetail detail(RideGroup group, UUID viewer) {
        List<GroupMember> ms = members.findByGroup(group.getId());
        Map<UUID, AppUser> byId = users.findByIdIn(ms.stream().map(GroupMember::getUserId).toList()).stream()
                .collect(Collectors.toMap(AppUser::getId, Function.identity()));
        Map<UUID, TripRequest> tripsById = trips.findByGroupId(group.getId()).stream()
                .collect(Collectors.toMap(TripRequest::getId, Function.identity()));
        boolean showContacts = CONTACTS_VISIBLE.contains(group.getStatus());
        List<MemberView> views = ms.stream().map(m -> {
            TripRequest t = tripsById.get(m.getTripRequestId());
            AppUser u = byId.get(m.getUserId());
            return new MemberView(m.getUserId(), u == null ? "Member" : u.getDisplayName(),
                    t == null ? 0 : t.getSeats(), t == null ? 0 : t.getBags(), m.isConfirmed(),
                    showContacts && u != null ? u.getPhone() : null, m.getJoinedAt());
        }).filter(Objects::nonNull).toList();
        return new GroupDetail(GroupSummary.of(group, null), views);
    }

    private void event(RideGroup g, String type, UUID actor) {
        event(g, type, actor, null);
    }

    /** {@code userId}: the member the event is about (who joined or left), when that is not obvious from the actor. */
    private void event(RideGroup g, String type, UUID actor, UUID userId) {
        String member = userId == null ? "" : ",\"userId\":\"" + userId + "\"";
        outbox.save(new OutboxEvent(g.getTenantId(), "group", g.getId(), type,
                "{\"groupId\":\"" + g.getId() + "\",\"actor\":\"" + actor + "\",\"status\":\"" + g.getStatus() + "\"" + member + "}"));
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
