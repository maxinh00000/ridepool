package com.ridepool.group;

import java.util.EnumSet;
import java.util.Set;

/**
 * Ride group lifecycle (docs/DESIGN.md section 9). All transitions are validated here, in one place.
 *
 * <pre>
 * OPEN -> FORMING -> LOCKED -> BOOKED -> COMPLETED
 *   \        \          \        \
 *    +--------+--> EXPIRED / CANCELLED
 * </pre>
 */
public enum GroupStatus {
    OPEN, FORMING, LOCKED, BOOKED, COMPLETED, EXPIRED, CANCELLED;

    public Set<GroupStatus> next() {
        return switch (this) {
            case OPEN -> EnumSet.of(FORMING, EXPIRED, CANCELLED);
            // FORMING -> OPEN when members leave and the group drops back to one person.
            case FORMING -> EnumSet.of(OPEN, LOCKED, EXPIRED, CANCELLED);
            case LOCKED -> EnumSet.of(BOOKED, CANCELLED);
            case BOOKED -> EnumSet.of(COMPLETED, CANCELLED);
            case COMPLETED, EXPIRED, CANCELLED -> EnumSet.noneOf(GroupStatus.class);
        };
    }

    public boolean canTransitionTo(GroupStatus target) {
        return next().contains(target);
    }

    public boolean isTerminal() {
        return next().isEmpty();
    }

    /** Whether new members may still join. */
    public boolean acceptsMembers() {
        return this == OPEN || this == FORMING;
    }
}
