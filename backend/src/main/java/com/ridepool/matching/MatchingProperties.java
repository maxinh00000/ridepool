package com.ridepool.matching;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Matching worker settings (prefix {@code ridepool.matching}).
 *
 * @param enabled        run the matching worker on this node
 * @param partitions     number of stream partitions (fixed for the life of the deployment)
 * @param leaseTtl       how long a node owns a partition without renewing it
 * @param maxDeliveries  attempts before a message is moved to the dead-letter stream
 * @param claimIdle      pending messages idle this long are taken over from a dead consumer
 */
@ConfigurationProperties("ridepool.matching")
public record MatchingProperties(
        Boolean enabled,
        Integer partitions,
        Duration leaseTtl,
        Integer maxDeliveries,
        Duration claimIdle) {

    public MatchingProperties {
        if (enabled == null) enabled = true;
        if (partitions == null || partitions < 1) partitions = 8;
        if (leaseTtl == null) leaseTtl = Duration.ofSeconds(15);
        if (maxDeliveries == null || maxDeliveries < 1) maxDeliveries = 5;
        if (claimIdle == null) claimIdle = Duration.ofSeconds(30);
    }
}
