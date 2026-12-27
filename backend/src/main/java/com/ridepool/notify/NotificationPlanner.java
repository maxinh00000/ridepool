package com.ridepool.notify;

import com.ridepool.fare.FareShare;
import com.ridepool.fare.FareShareRepository;
import com.ridepool.group.GroupMember;
import com.ridepool.group.GroupMemberRepository;
import com.ridepool.group.GroupService;
import com.ridepool.group.GroupStatus;
import com.ridepool.group.RideGroup;
import com.ridepool.group.RideGroupRepository;
import com.ridepool.notify.NotificationTemplates.GroupInfo;
import com.ridepool.trip.TripRequest;
import com.ridepool.trip.TripRequestRepository;
import com.ridepool.trip.TripStatus;
import com.ridepool.user.AppUser;
import com.ridepool.user.UserRepository;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Decides who should hear about an event and writes their notification rows (docs/DESIGN.md section 10.2).
 *
 * <p>Events are handled some time after they happened, and at least once. So every rule reads the
 * <em>current</em> state and stays quiet when the event no longer matters: a "you're matched" for
 * a group that has already locked is replaced by the "confirmed" email, a member who has since left
 * gets nothing, and a released trip that was matched again gets only the new match. Inserts are
 * idempotent on (event, user), so a redelivered event sends nothing twice.
 */
@Service
public class NotificationPlanner {

    /** A notification to write: who, what kind, and the rendered email. */
    record Planned(AppUser to, NotificationKind kind, NotificationEmail email) {}

    private static final Set<GroupStatus> GATHERING = EnumSet.of(GroupStatus.OPEN, GroupStatus.FORMING);

    private final RideGroupRepository groups;
    private final GroupMemberRepository members;
    private final TripRequestRepository trips;
    private final UserRepository users;
    private final FareShareRepository shares;
    private final NotificationRepository notifications;
    private final NotificationTemplates templates;

    public NotificationPlanner(RideGroupRepository groups, GroupMemberRepository members, TripRequestRepository trips,
                               UserRepository users, FareShareRepository shares, NotificationRepository notifications,
                               NotificationProperties props) {
        this.groups = groups;
        this.members = members;
        this.trips = trips;
        this.users = users;
        this.shares = shares;
        this.notifications = notifications;
        this.templates = new NotificationTemplates(props.appUrl(), props.zone());
    }

    /** Plans and stores notifications for one event. Returns how many new rows were written. */
    @Transactional
    public int handle(StreamEvent e) {
        int written = 0;
        for (Planned p : plan(e)) {
            if (!p.to().isEmailNotifications()) continue;
            written += notifications.insertIfAbsent(UUID.randomUUID(), e.tenantId(), p.to().getId(), e.eventId(),
                    p.kind().name(), "group".equals(e.aggregateType()) ? e.aggregateId() : null,
                    p.email().subject(), p.email().text(), p.email().html());
        }
        return written;
    }

    List<Planned> plan(StreamEvent e) {
        return switch (e.eventType()) {
            case "group.created" -> groupCreated(e);
            case "group.member_joined" -> memberJoined(e);
            case "group.member_left" -> memberLeft(e);
            case "group.locked" -> locked(e);
            case "group.booked" -> booked(e);
            case "fare.corrected" -> fareCorrected(e);
            case "fare.paid" -> paid(e);
            case "fare.unpaid" -> unpaid(e);
            case "trip.expired" -> tripExpired(e);
            case "trip.released" -> tripReleased(e);
            default -> List.of();   // trip.created, member_confirmed, group.expired...: nobody needs an email
        };
    }

    // ================================================================== group events

    /** The matcher formed a group of 2+ trips. A one-person group someone opened by hand is not news. */
    private List<Planned> groupCreated(StreamEvent e) {
        return withGroup(e, g -> {
            if (g.group.getStatus() != GroupStatus.FORMING) return List.of();
            return g.memberUsers().stream()
                    .map(u -> new Planned(u, NotificationKind.MATCHED, templates.matched(u.getDisplayName(), g.info())))
                    .toList();
        });
    }

    /** The joiner hears "you're matched" only if the matcher put them there; the others hear who joined. */
    private List<Planned> memberJoined(StreamEvent e) {
        Optional<UUID> joined = e.uuid("userId");
        if (joined.isEmpty()) return List.of();
        boolean bySystem = e.uuid("actor").map(GroupService.SYSTEM::equals).orElse(false);
        return withGroup(e, g -> {
            if (!GATHERING.contains(g.group.getStatus()) || !g.isMember(joined.get())) return List.of();
            String who = g.name(joined.get());
            List<Planned> out = new ArrayList<>();
            for (GroupMember m : g.members) {
                AppUser u = g.users.get(m.getUserId());
                if (u == null) continue;
                if (m.getUserId().equals(joined.get())) {
                    if (bySystem) out.add(new Planned(u, NotificationKind.MATCHED, templates.matched(u.getDisplayName(), g.info())));
                } else {
                    out.add(new Planned(u, NotificationKind.MEMBER_JOINED,
                            templates.memberJoined(u.getDisplayName(), who, g.info(), m.isConfirmed())));
                }
            }
            return out;
        });
    }

    private List<Planned> memberLeft(StreamEvent e) {
        Optional<UUID> left = e.uuid("userId").or(() -> e.uuid("actor"));
        if (left.isEmpty()) return List.of();
        return withGroup(e, g -> {
            if (!GATHERING.contains(g.group.getStatus())) return List.of();   // CANCELLED: nobody left to tell
            String who = users.findById(left.get()).map(AppUser::getDisplayName).orElse("A rider");
            return g.memberUsers().stream()
                    .filter(u -> !u.getId().equals(left.get()))
                    .map(u -> new Planned(u, NotificationKind.MEMBER_LEFT, templates.memberLeft(u.getDisplayName(), who, g.info())))
                    .toList();
        });
    }

    private List<Planned> locked(StreamEvent e) {
        return withGroup(e, g -> {
            if (g.group.getStatus() != GroupStatus.LOCKED && g.group.getStatus() != GroupStatus.BOOKED) return List.of();
            return g.memberUsers().stream()
                    .map(u -> new Planned(u, NotificationKind.LOCKED, templates.locked(u.getDisplayName(), g.info())))
                    .toList();
        });
    }

    // ================================================================== fare events

    /** Everyone but the payer: who booked, and what you owe. Amounts are read now, so a later correction is reflected. */
    private List<Planned> booked(StreamEvent e) {
        return withBookedGroup(e, (g, payer, share) -> share.isPaid() ? null
                : new Planned(g.users.get(share.getUserId()), NotificationKind.BOOKED,
                        templates.booked(g.name(share.getUserId()), payer, share.getAmountPaise(),
                                g.group.getTotalFarePaise(), g.info())));
    }

    private List<Planned> fareCorrected(StreamEvent e) {
        return withBookedGroup(e, (g, payer, share) -> share.isPaid() ? null
                : new Planned(g.users.get(share.getUserId()), NotificationKind.FARE_CORRECTED,
                        templates.fareCorrected(g.name(share.getUserId()), payer, share.getAmountPaise(),
                                g.group.getTotalFarePaise(), g.info())));
    }

    /** To the payer, when a rider marks their own share paid. (The payer marking "received" needs no email.) */
    private List<Planned> paid(StreamEvent e) {
        Optional<UUID> rider = e.uuid("userId");
        if (rider.isEmpty() || !rider.equals(e.uuid("actor"))) return List.of();
        return withGroup(e, g -> {
            UUID payerId = g.group.getBookedBy();
            AppUser payer = payerId == null ? null : g.users.get(payerId);
            Optional<FareShare> share = shares.findById(new FareShare.Key(g.group.getId(), rider.get()));
            if (payer == null || rider.get().equals(payerId) || share.isEmpty() || !share.get().isPaid()) return List.of();
            return List.of(new Planned(payer, NotificationKind.PAID,
                    templates.paid(payer.getDisplayName(), g.name(rider.get()), share.get().getAmountPaise(), g.info())));
        });
    }

    /** To the rider, when the payer says their money did not arrive (and it is still marked unpaid). */
    private List<Planned> unpaid(StreamEvent e) {
        Optional<UUID> rider = e.uuid("userId");
        if (rider.isEmpty()) return List.of();
        return withGroup(e, g -> {
            AppUser u = g.users.get(rider.get());
            Optional<FareShare> share = shares.findById(new FareShare.Key(g.group.getId(), rider.get()));
            if (u == null || g.group.getBookedBy() == null || share.isEmpty() || share.get().isPaid()) return List.of();
            return List.of(new Planned(u, NotificationKind.UNPAID,
                    templates.unpaid(u.getDisplayName(), g.name(g.group.getBookedBy()), share.get().getAmountPaise(), g.info())));
        });
    }

    // ================================================================== trip events

    private List<Planned> tripExpired(StreamEvent e) {
        return withTrip(e, TripStatus.EXPIRED, (t, u) -> new Planned(u, NotificationKind.TRIP_EXPIRED,
                templates.tripExpired(u.getDisplayName(), t.getDestLabel(), t.getDepartEarliest())));
    }

    /** Only while it is still waiting: if the matcher already found a new group, that email says it all. */
    private List<Planned> tripReleased(StreamEvent e) {
        return withTrip(e, TripStatus.PENDING, (t, u) -> new Planned(u, NotificationKind.TRIP_RELEASED,
                templates.tripReleased(u.getDisplayName(), t.getDestLabel(), t.getDepartEarliest())));
    }

    // ================================================================== loading

    /** A group with its current members and their user rows, loaded in three queries. */
    private record LoadedGroup(RideGroup group, List<GroupMember> members, Map<UUID, AppUser> users) {

        boolean isMember(UUID userId) {
            return members.stream().anyMatch(m -> m.getUserId().equals(userId));
        }

        String name(UUID userId) {
            AppUser u = users.get(userId);
            return u == null ? "A rider" : u.getDisplayName();
        }

        List<AppUser> memberUsers() {
            return members.stream().map(m -> users.get(m.getUserId())).filter(java.util.Objects::nonNull).toList();
        }

        GroupInfo info() {
            List<String> names = members.stream().map(m -> name(m.getUserId())).toList();
            return new GroupInfo(group.getId(), group.getDestLabel(), group.getWindowStart(), group.getWindowEnd(),
                    group.getDepartAt(), group.getConfirmDeadline(), names);
        }
    }

    private List<Planned> withGroup(StreamEvent e, Function<LoadedGroup, List<Planned>> rule) {
        if (!"group".equals(e.aggregateType())) return List.of();
        Optional<RideGroup> group = groups.findByIdAndTenantId(e.aggregateId(), e.tenantId());
        if (group.isEmpty()) return List.of();
        List<GroupMember> ms = members.findByGroup(group.get().getId());
        List<UUID> ids = new ArrayList<>(ms.stream().map(GroupMember::getUserId).toList());
        if (group.get().getBookedBy() != null && !ids.contains(group.get().getBookedBy())) ids.add(group.get().getBookedBy());
        Map<UUID, AppUser> byId = users.findByIdIn(ids).stream()
                .filter(u -> u.getTenantId().equals(e.tenantId()))   // never cross tenants, whatever the event says
                .collect(Collectors.toMap(AppUser::getId, Function.identity()));
        return rule.apply(new LoadedGroup(group.get(), ms, byId));
    }

    private interface ShareRule {
        Planned apply(LoadedGroup g, String payerName, FareShare share);
    }

    /** One email per rider share (not the payer's), skipping riders who have since left or turned email off. */
    private List<Planned> withBookedGroup(StreamEvent e, ShareRule rule) {
        return withGroup(e, g -> {
            if (g.group.getStatus() != GroupStatus.BOOKED || g.group.getBookedBy() == null) return List.of();
            String payer = g.name(g.group.getBookedBy());
            List<Planned> out = new ArrayList<>();
            for (FareShare s : shares.findByGroupId(g.group.getId())) {
                if (s.getUserId().equals(g.group.getBookedBy()) || !g.users.containsKey(s.getUserId())) continue;
                Planned p = rule.apply(g, payer, s);
                if (p != null) out.add(p);
            }
            return out;
        });
    }

    private List<Planned> withTrip(StreamEvent e, TripStatus expected,
                                   java.util.function.BiFunction<TripRequest, AppUser, Planned> rule) {
        if (!"trip".equals(e.aggregateType())) return List.of();
        Optional<TripRequest> trip = trips.findById(e.aggregateId())
                .filter(t -> t.getTenantId().equals(e.tenantId()) && t.getStatus() == expected);
        if (trip.isEmpty()) return List.of();
        return users.findByIdAndTenantId(trip.get().getUserId(), e.tenantId())
                .map(u -> List.of(rule.apply(trip.get(), u)))
                .orElse(List.of());
    }
}
