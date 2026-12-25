package com.ridepool.group;

import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Enforces confirmation deadlines (docs/DESIGN.md section 9).
 *
 * <p>Postgres is the source of truth: each run locks the next overdue FORMING group with
 * FOR UPDATE SKIP LOCKED (indexed), processes it in its own transaction, and repeats. Safe with
 * any number of app nodes, and nothing is lost if a node crashes mid-run: the group simply stays
 * overdue until the next sweep picks it up.
 */
@Component
@ConditionalOnProperty(name = "ridepool.groups.sweeper-enabled", havingValue = "true", matchIfMissing = true)
public class GroupDeadlineSweeper {

    private static final Logger log = LoggerFactory.getLogger(GroupDeadlineSweeper.class);
    static final int MAX_PER_RUN = 100;

    private final RideGroupRepository groups;
    private final GroupService service;
    private final TransactionTemplate tx;
    private final Clock clock;

    public GroupDeadlineSweeper(RideGroupRepository groups, GroupService service, TransactionTemplate tx, Clock clock) {
        this.groups = groups;
        this.service = service;
        this.tx = tx;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${ridepool.groups.sweep-interval-ms:5000}")
    public void sweep() {
        for (int i = 0; i < MAX_PER_RUN; i++) {
            try {
                Boolean processed = tx.execute(status -> groups.lockNextDue(clock.instant())
                        .map(g -> { service.processDeadline(g); return true; })
                        .orElse(false));
                if (!Boolean.TRUE.equals(processed)) return;
            } catch (RuntimeException e) {
                log.warn("Deadline processing failed, will retry next sweep: {}", e.getMessage());
                return;
            }
        }
    }
}
