package com.ridepool.group;

import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class GroupDtos {

    private GroupDtos() {}

    public record TripRef(@NotNull UUID tripId) {}

    /** What non-members see when browsing: no names, no contact details. */
    public record GroupSummary(
            UUID id,
            GroupStatus status,
            String destLabel,
            Instant windowStart,
            Instant windowEnd,
            int seatsTaken,
            int capacity,
            Instant confirmDeadline,
            Instant departAt,
            Double matchScore) {

        static GroupSummary of(RideGroup g, Double score) {
            return new GroupSummary(g.getId(), g.getStatus(), g.getDestLabel(), g.getWindowStart(), g.getWindowEnd(),
                    g.getSeatsTaken(), g.getCapacity(), g.getConfirmDeadline(), g.getDepartAt(), score);
        }
    }

    /** Phone is null until the group is LOCKED: contact details are shared only with confirmed co-riders. */
    public record MemberView(UUID userId, String displayName, int seats, int bags, boolean confirmed,
                             String phone, Instant joinedAt) {}

    public record GroupDetail(GroupSummary group, List<MemberView> members) {}
}
