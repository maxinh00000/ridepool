package com.ridepool.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class GroupStatusTest {

    @Test
    void happyPathIsAllowed() {
        RideGroup g = new RideGroup(UUID.randomUUID(), 4, "Airport");
        g.transitionTo(GroupStatus.FORMING);
        g.transitionTo(GroupStatus.LOCKED);
        g.transitionTo(GroupStatus.BOOKED);
        g.transitionTo(GroupStatus.COMPLETED);
        assertThat(g.getStatus().isTerminal()).isTrue();
    }

    @Test
    void cannotSkipConfirmationOrReviveTerminalGroups() {
        assertThat(GroupStatus.OPEN.canTransitionTo(GroupStatus.BOOKED)).isFalse();
        assertThat(GroupStatus.LOCKED.canTransitionTo(GroupStatus.OPEN)).isFalse();
        for (GroupStatus terminal : new GroupStatus[]{GroupStatus.COMPLETED, GroupStatus.EXPIRED, GroupStatus.CANCELLED}) {
            for (GroupStatus any : GroupStatus.values()) {
                assertThat(terminal.canTransitionTo(any)).isFalse();
            }
        }
    }

    @Test
    void invalidTransitionThrows() {
        RideGroup g = new RideGroup(UUID.randomUUID(), 4, "Airport");
        assertThatThrownBy(() -> g.transitionTo(GroupStatus.COMPLETED)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void seatsCannotExceedCapacityOrBeAddedAfterLock() {
        RideGroup g = new RideGroup(UUID.randomUUID(), 4, "Airport");
        g.addSeats(3);
        assertThatThrownBy(() -> g.addSeats(2)).isInstanceOf(IllegalStateException.class);

        g.transitionTo(GroupStatus.FORMING);
        g.transitionTo(GroupStatus.LOCKED);
        assertThatThrownBy(() -> g.addSeats(1)).isInstanceOf(IllegalStateException.class);
    }
}
