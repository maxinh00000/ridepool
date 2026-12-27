package com.ridepool.fare;

import com.ridepool.common.ForbiddenException;
import com.ridepool.common.NotFoundException;
import com.ridepool.common.TenantContext;
import com.ridepool.fare.FareSplitter.Rider;
import com.ridepool.group.GroupMember;
import com.ridepool.group.GroupMemberRepository;
import com.ridepool.group.GroupStatus;
import com.ridepool.group.RideGroup;
import com.ridepool.group.RideGroupRepository;
import com.ridepool.outbox.OutboxEvent;
import com.ridepool.outbox.OutboxRepository;
import com.ridepool.trip.TripRequest;
import com.ridepool.trip.TripRequestRepository;
import com.ridepool.user.AppUser;
import com.ridepool.user.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Fare split (docs/DESIGN.md section 14). After a group LOCKS, one member books the cab and
 * records the fare; the group becomes BOOKED and everyone owes the payer their seat-weighted share.
 * Riders pay over UPI using a deep link and mark themselves paid; the payer can also mark or unmark.
 * RidePool never holds or moves money.
 *
 * <p>Every write locks the group row first, so two members recording a fare at the same moment
 * cannot both succeed (the second sees BOOKED and gets 409), and paid/unpaid updates serialise.
 */
@Service
public class FareService {

    static final long MIN_FARE_PAISE = 100;            // Rs 1
    static final long MAX_FARE_PAISE = 2_000_000;      // Rs 20,000: anything above is almost surely a typo

    public record PayerView(UUID userId, String displayName, String upiId, String phone) {}

    public record ShareView(UUID userId, String displayName, int seats, long amountPaise, boolean payer,
                            boolean paid, Instant paidAt) {}

    /**
     * @param myPayLink UPI deep link for the viewer's own unpaid share; null for the payer or once paid
     * @param settled   everyone has paid the payer back
     */
    public record FareView(UUID groupId, long totalPaise, Instant bookedAt, PayerView payer, List<ShareView> shares,
                           long myAmountPaise, String myPayLink, boolean settled, boolean canCorrect) {}

    private final RideGroupRepository groups;
    private final GroupMemberRepository members;
    private final TripRequestRepository trips;
    private final UserRepository users;
    private final FareShareRepository shares;
    private final OutboxRepository outbox;
    private final Clock clock;

    public FareService(RideGroupRepository groups, GroupMemberRepository members, TripRequestRepository trips,
                       UserRepository users, FareShareRepository shares, OutboxRepository outbox, Clock clock) {
        this.groups = groups;
        this.members = members;
        this.trips = trips;
        this.users = users;
        this.shares = shares;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** "I booked the cab and paid this much": LOCKED -> BOOKED, shares created. */
    @Transactional
    public FareView record(UUID groupId, long totalPaise) {
        UUID me = TenantContext.userId();
        RideGroup group = lockMemberGroup(groupId, me);
        if (group.getStatus() != GroupStatus.LOCKED) {
            throw new IllegalStateException(group.getStatus() == GroupStatus.BOOKED
                    ? "Someone in this group already recorded the fare"
                    : "The fare can be recorded once everyone has confirmed (group is " + group.getStatus() + ")");
        }
        checkBounds(totalPaise);
        AppUser payer = users.findByIdAndTenantId(me, group.getTenantId()).orElseThrow();
        if (payer.getUpiId() == null) {
            throw new IllegalArgumentException("Add your UPI ID in your profile first, so co-riders can pay you back");
        }

        Map<UUID, Long> split = FareSplitter.split(totalPaise, riders(group));
        Map<UUID, Integer> seats = seatsByUser(group);
        Instant now = clock.instant();
        split.forEach((userId, amount) -> {
            FareShare share = new FareShare(groupId, userId, seats.get(userId), amount);
            if (userId.equals(me)) share.markPaid(me, now);   // the payer's own share is settled by paying the cab
            shares.save(share);
        });
        group.book(me, totalPaise, now);
        event(group, "group.booked", me);
        return view(group, me);
    }

    /** The payer fixes a mistyped fare. Only while nobody has paid them yet, so no one paid the wrong amount. */
    @Transactional
    public FareView correct(UUID groupId, long totalPaise) {
        UUID me = TenantContext.userId();
        RideGroup group = lockMemberGroup(groupId, me);
        requireBooked(group);
        if (!me.equals(group.getBookedBy())) throw new ForbiddenException("Only the person who booked the cab can change the fare");
        checkBounds(totalPaise);
        List<FareShare> current = shares.findByGroupId(groupId);
        if (current.stream().anyMatch(s -> s.isPaid() && !s.getUserId().equals(me))) {
            throw new IllegalStateException("Someone has already paid you; the fare can no longer be changed here");
        }
        Map<UUID, Long> split = FareSplitter.split(totalPaise, riders(group));
        current.forEach(s -> s.setAmountPaise(split.get(s.getUserId())));
        group.correctFare(totalPaise);
        event(group, "fare.corrected", me);
        return view(group, me);
    }

    /** Mark a share paid: the rider themselves ("I've paid") or the payer ("received"). */
    @Transactional
    public FareView markPaid(UUID groupId, UUID userId) {
        UUID me = TenantContext.userId();
        RideGroup group = lockMemberGroup(groupId, me);
        requireBooked(group);
        if (!me.equals(userId) && !me.equals(group.getBookedBy())) {
            throw new ForbiddenException("You can only mark your own share, unless you booked the cab");
        }
        FareShare share = shares.findById(new FareShare.Key(groupId, userId))
                .orElseThrow(() -> new NotFoundException("No share for that rider"));
        share.markPaid(me, clock.instant());
        event(group, "fare.paid", me, userId);
        return view(group, me);
    }

    /** The payer says a payment did not actually arrive. */
    @Transactional
    public FareView markUnpaid(UUID groupId, UUID userId) {
        UUID me = TenantContext.userId();
        RideGroup group = lockMemberGroup(groupId, me);
        requireBooked(group);
        if (!me.equals(group.getBookedBy())) throw new ForbiddenException("Only the person who booked the cab can do this");
        if (userId.equals(me)) throw new IllegalArgumentException("Your own share is settled by paying for the cab");
        FareShare share = shares.findById(new FareShare.Key(groupId, userId))
                .orElseThrow(() -> new NotFoundException("No share for that rider"));
        share.markUnpaid();
        event(group, "fare.unpaid", me, userId);
        return view(group, me);
    }

    @Transactional(readOnly = true)
    public FareView get(UUID groupId) {
        UUID me = TenantContext.userId();
        RideGroup group = groups.findByIdAndTenantId(groupId, TenantContext.tenantId())
                .orElseThrow(() -> new NotFoundException("Group " + groupId + " not found"));
        if (!members.isMember(groupId, me)) throw new NotFoundException("Group " + groupId + " not found");
        if (group.getBookedBy() == null) throw new NotFoundException("No fare has been recorded for this group yet");
        return view(group, me);
    }

    // ------------------------------------------------------------------ helpers

    private RideGroup lockMemberGroup(UUID groupId, UUID me) {
        RideGroup group = groups.findForUpdate(groupId, TenantContext.tenantId())
                .orElseThrow(() -> new NotFoundException("Group " + groupId + " not found"));
        if (!members.isMember(groupId, me)) throw new NotFoundException("Group " + groupId + " not found");
        return group;
    }

    private static void requireBooked(RideGroup group) {
        if (group.getStatus() != GroupStatus.BOOKED || group.getBookedBy() == null) {
            throw new IllegalStateException("No fare has been recorded for this group yet");
        }
    }

    private static void checkBounds(long totalPaise) {
        if (totalPaise < MIN_FARE_PAISE || totalPaise > MAX_FARE_PAISE) {
            throw new IllegalArgumentException("Enter a fare between Rs 1 and Rs 20,000");
        }
    }

    /** Riders in join order, weighted by the seats their trip takes. */
    private List<Rider> riders(RideGroup group) {
        Map<UUID, Integer> seats = seatsByUser(group);
        return members.findByGroup(group.getId()).stream()
                .sorted(Comparator.comparing(GroupMember::getJoinedAt).thenComparing(GroupMember::getUserId))
                .map(m -> new Rider(m.getUserId(), seats.get(m.getUserId())))
                .toList();
    }

    private Map<UUID, Integer> seatsByUser(RideGroup group) {
        return trips.findByGroupId(group.getId()).stream()
                .collect(Collectors.toMap(TripRequest::getUserId, TripRequest::getSeats));
    }

    private FareView view(RideGroup group, UUID viewer) {
        List<FareShare> all = shares.findByGroupId(group.getId());
        Map<UUID, AppUser> byId = users.findByIdIn(all.stream().map(FareShare::getUserId).toList()).stream()
                .collect(Collectors.toMap(AppUser::getId, Function.identity()));
        AppUser payer = byId.get(group.getBookedBy());
        Map<UUID, Integer> order = joinOrder(group);

        List<ShareView> views = all.stream()
                .sorted(Comparator.comparing((FareShare s) -> !s.getUserId().equals(group.getBookedBy()))
                        .thenComparing(s -> order.getOrDefault(s.getUserId(), Integer.MAX_VALUE)))
                .map(s -> new ShareView(s.getUserId(), name(byId.get(s.getUserId())), s.getSeats(), s.getAmountPaise(),
                        s.getUserId().equals(group.getBookedBy()), s.isPaid(), s.getPaidAt()))
                .toList();

        FareShare mine = all.stream().filter(s -> s.getUserId().equals(viewer)).findFirst().orElse(null);
        String link = null;
        if (mine != null && !mine.isPaid() && payer != null && payer.getUpiId() != null) {
            String place = group.getDestLabel() == null ? "shared cab" : group.getDestLabel();
            link = UpiLink.pay(payer.getUpiId(), name(payer), mine.getAmountPaise(), "RidePool: " + place);
        }
        boolean settled = all.stream().allMatch(FareShare::isPaid);
        boolean canCorrect = viewer.equals(group.getBookedBy())
                && all.stream().noneMatch(s -> s.isPaid() && !s.getUserId().equals(viewer));
        return new FareView(group.getId(), group.getTotalFarePaise(), group.getBookedAt(),
                new PayerView(group.getBookedBy(), name(payer), payer == null ? null : payer.getUpiId(),
                        payer == null ? null : payer.getPhone()),
                views, mine == null ? 0 : mine.getAmountPaise(), link, settled, canCorrect);
    }

    private Map<UUID, Integer> joinOrder(RideGroup group) {
        List<GroupMember> ms = members.findByGroup(group.getId());
        Map<UUID, Integer> order = new java.util.HashMap<>();
        for (int i = 0; i < ms.size(); i++) order.put(ms.get(i).getUserId(), i);
        return order;
    }

    private static String name(AppUser u) {
        return u == null ? "Member" : u.getDisplayName();
    }

    private void event(RideGroup g, String type, UUID actor) {
        event(g, type, actor, null);
    }

    /** {@code userId}: whose share the event is about. */
    private void event(RideGroup g, String type, UUID actor, UUID userId) {
        String share = userId == null ? "" : ",\"userId\":\"" + userId + "\"";
        outbox.save(new OutboxEvent(g.getTenantId(), "group", g.getId(), type,
                "{\"groupId\":\"" + g.getId() + "\",\"actor\":\"" + actor + "\"" + share + "}"));
    }
}
