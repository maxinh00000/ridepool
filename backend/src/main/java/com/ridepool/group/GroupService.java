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
import com.ridepool.trip.TripRequest;
import com.ridepool.trip.TripRequestRepository;
import com.ridepool.trip.TripStatus;
import com.ridepool.user.AppUser;
import com.ridepool.user.UserRepository;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manual grouping (milestone 1): create a group from your trip, browse compatible groups, join,
 * leave. Automatic matching workers (milestone 2) will call the same join logic.
 *
 * <p>Concurrency (docs/DESIGN.md section 8.4): joins and leaves lock the group row first, then the
 * trip row. A consistent lock order prevents deadlocks; the group lock serialises everyone racing
 * for the same seats; UNIQUE(trip_request_id) in group_members is the final backstop.
 */
@Service
public class GroupService {

    static final int CAB_CAPACITY = 4;
    private static final EnumSet<GroupStatus> BROWSABLE = EnumSet.of(GroupStatus.OPEN, GroupStatus.FORMING);

    private final RideGroupRepository groups;
    private final GroupMemberRepository members;
    private final TripRequestRepository trips;
    private final UserRepository users;
    private final OutboxRepository outbox;
    private final MatchScorer scorer;

    public GroupService(RideGroupRepository groups, GroupMemberRepository members, TripRequestRepository trips,
                        UserRepository users, OutboxRepository outbox, MatchScorer scorer) {
        this.groups = groups;
        this.members = members;
        this.trips = trips;
        this.users = users;
        this.outbox = outbox;
        this.scorer = scorer;
    }

    @Transactional
    public GroupDetail createFromTrip(UUID tripId) {
        UUID tenantId = TenantContext.tenantId();
        UUID userId = TenantContext.userId();
        TripRequest trip = trips.findOwnForUpdate(tripId, tenantId, userId)
                .orElseThrow(() -> new NotFoundException("Trip " + tripId + " not found"));

        RideGroup group = new RideGroup(tenantId, CAB_CAPACITY, trip.getDestLabel());
        group.setWindow(trip.window());
        group.setDestination(trip.destination());
        group.addSeats(trip.getSeats());
        groups.save(group);

        trip.assignTo(group.getId());
        members.saveAndFlush(new GroupMember(group.getId(), trip.getId(), userId));
        event(group, "group.created", userId);
        return detail(group);
    }

    /** Open groups my trip could join, best match first. Scoring reuses the matching engine. */
    @Transactional(readOnly = true)
    public List<GroupSummary> suggestionsFor(UUID tripId) {
        UUID tenantId = TenantContext.tenantId();
        TripRequest trip = trips.findByIdAndTenantIdAndUserId(tripId, tenantId, TenantContext.userId())
                .orElseThrow(() -> new NotFoundException("Trip " + tripId + " not found"));
        if (trip.getStatus() != TripStatus.PENDING) return List.of();

        TimeWindow w = trip.window();
        List<RideGroup> nearby = groups
                .findTop50ByTenantIdAndStatusInAndWindowStartLessThanEqualAndWindowEndGreaterThanEqualOrderByWindowStartAsc(
                        tenantId, BROWSABLE, w.latest(), w.earliest());
        if (nearby.isEmpty()) return List.of();

        // One query for all members' trips of all candidate groups (no N+1).
        Map<UUID, List<TripCandidate>> membersByGroup = trips.findByGroupIdIn(nearby.stream().map(RideGroup::getId).toList())
                .stream().collect(Collectors.groupingBy(TripRequest::getGroupId,
                        Collectors.mapping(TripRequest::toCandidate, Collectors.toList())));

        TripCandidate me = trip.toCandidate();
        return nearby.stream()
                .map(g -> {
                    OptionalDouble s = scorer.scoreJoin(membersByGroup.getOrDefault(g.getId(), List.of()), me);
                    return s.isPresent() ? GroupSummary.of(g, round(s.getAsDouble())) : null;
                })
                .filter(java.util.Objects::nonNull)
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

        if (!group.getStatus().acceptsMembers()) throw new IllegalStateException("Group is " + group.getStatus());
        if (members.isMember(groupId, userId)) throw new IllegalStateException("You are already in this group");
        if (trip.getStatus() != TripStatus.PENDING) throw new IllegalStateException("Trip is already " + trip.getStatus());

        List<TripCandidate> current = trips.findByGroupId(groupId).stream().map(TripRequest::toCandidate).toList();
        if (scorer.scoreJoin(current, trip.toCandidate()).isEmpty()) {
            throw new IllegalStateException("Your trip does not fit this group (time, route, seats or bags)");
        }

        group.addSeats(trip.getSeats());   // throws if full
        group.setWindow(group.window().intersect(trip.window()).orElseThrow());
        if (group.getStatus() == GroupStatus.OPEN) group.transitionTo(GroupStatus.FORMING);

        trip.assignTo(group.getId());
        members.saveAndFlush(new GroupMember(groupId, trip.getId(), userId));
        event(group, "group.member_joined", userId);
        return detail(group);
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
        TripRequest trip = trips.findOwnForUpdate(me.getTripRequestId(), tenantId, userId).orElseThrow();

        members.delete(me);
        members.flush();
        group.removeSeats(trip.getSeats());
        trip.release();

        List<TripRequest> remaining = trips.findByGroupId(groupId).stream()
                .filter(t -> !t.getId().equals(trip.getId())).toList();
        if (remaining.isEmpty()) {
            group.transitionTo(GroupStatus.CANCELLED);
        } else {
            // Recompute the common window from who is left: it can only grow back.
            TimeWindow w = remaining.get(0).window();
            for (TripRequest t : remaining.subList(1, remaining.size())) w = w.intersect(t.window()).orElseThrow();
            group.setWindow(w);
            if (remaining.size() == 1 && group.getStatus() == GroupStatus.FORMING) group.transitionTo(GroupStatus.OPEN);
        }
        event(group, "group.member_left", userId);
        return GroupSummary.of(group, null);
    }

    @Transactional(readOnly = true)
    public GroupDetail get(UUID groupId) {
        RideGroup group = requireMemberGroup(groupId);
        return detail(group);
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

    private GroupDetail detail(RideGroup group) {
        List<GroupMember> ms = members.findByGroup(group.getId());
        Map<UUID, AppUser> byId = users.findByIdIn(ms.stream().map(GroupMember::getUserId).toList()).stream()
                .collect(Collectors.toMap(AppUser::getId, Function.identity()));
        Map<UUID, TripRequest> tripsById = trips.findByGroupId(group.getId()).stream()
                .collect(Collectors.toMap(TripRequest::getId, Function.identity()));
        List<MemberView> views = ms.stream().map(m -> {
            TripRequest t = tripsById.get(m.getTripRequestId());
            AppUser u = byId.get(m.getUserId());
            return new MemberView(m.getUserId(), u == null ? "Member" : u.getDisplayName(),
                    t == null ? 0 : t.getSeats(), t == null ? 0 : t.getBags(), m.getJoinedAt());
        }).toList();
        return new GroupDetail(GroupSummary.of(group, null), views);
    }

    private void event(RideGroup g, String type, UUID actor) {
        outbox.save(new OutboxEvent(g.getTenantId(), "group", g.getId(), type,
                "{\"groupId\":\"" + g.getId() + "\",\"actor\":\"" + actor + "\",\"status\":\"" + g.getStatus() + "\"}"));
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
