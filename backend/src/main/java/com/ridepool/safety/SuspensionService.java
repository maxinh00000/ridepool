package com.ridepool.safety;

import com.ridepool.auth.RefreshTokenRepository;
import com.ridepool.common.NotFoundException;
import com.ridepool.group.GroupMemberRepository;
import com.ridepool.group.GroupService;
import com.ridepool.outbox.OutboxRepository;
import com.ridepool.trip.TripEvents;
import com.ridepool.trip.TripRequest;
import com.ridepool.trip.TripRequestRepository;
import com.ridepool.trip.TripStatus;
import com.ridepool.user.AppUser;
import com.ridepool.user.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Suspending a user (docs/DESIGN.md section 13.2), in one transaction:
 * <ol>
 *   <li>mark the user suspended: sign-in is refused from now on;</li>
 *   <li>revoke every refresh token, and (after commit) set the Redis marker that refuses their
 *       still-valid access tokens;</li>
 *   <li>cancel their PENDING trips, so matching never places them again;</li>
 *   <li>take them out of groups that are still forming; the others are told someone left.</li>
 * </ol>
 * Pending trips go first: if matching grabs one of them at the same moment, the row lock makes us
 * wait, and the group it joined is then visible to step 4.
 */
@Service
public class SuspensionService {

    private static final Logger log = LoggerFactory.getLogger(SuspensionService.class);

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final TripRequestRepository trips;
    private final GroupMemberRepository members;
    private final GroupService groups;
    private final OutboxRepository outbox;
    private final SuspensionMarker marker;
    private final Clock clock;

    public SuspensionService(UserRepository users, RefreshTokenRepository refreshTokens, TripRequestRepository trips,
                             GroupMemberRepository members, GroupService groups, OutboxRepository outbox,
                             SuspensionMarker marker, Clock clock) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.trips = trips;
        this.members = members;
        this.groups = groups;
        this.outbox = outbox;
        this.marker = marker;
        this.clock = clock;
    }

    /** @return false if the user was already suspended (nothing changes) */
    @Transactional
    public boolean suspend(UUID userId, String reason) {
        AppUser user = users.findById(userId).orElseThrow(() -> new NotFoundException("User " + userId + " not found"));
        if (user.isSuspended()) return false;
        Instant now = clock.instant();
        user.suspend(now, reason);
        refreshTokens.revokeAllForUser(userId, now);

        int cancelled = 0;
        for (TripRequest t : trips.findByUserIdAndStatus(userId, TripStatus.PENDING)) {
            TripRequest locked = trips.findByIdForUpdate(t.getId()).orElseThrow();
            if (locked.getStatus() != TripStatus.PENDING) continue;   // matched meanwhile: handled below
            locked.cancel();
            outbox.save(TripEvents.cancelled(locked));
            cancelled++;
        }
        int removed = 0;
        for (UUID groupId : members.groupIdsOfUser(userId)) {
            if (groups.removeSuspended(groupId, user.getTenantId(), userId)) removed++;
        }
        marker.markAfterCommit(userId);
        log.info("Suspended user {} ({}): {} pending trips cancelled, removed from {} forming groups",
                userId, reason, cancelled, removed);
        return true;
    }

    @Transactional
    public void unsuspend(UUID userId) {
        AppUser user = users.findById(userId).orElseThrow(() -> new NotFoundException("User " + userId + " not found"));
        user.unsuspend();
        marker.clearAfterCommit(userId);
        log.info("Unsuspended user {}", userId);
    }
}
