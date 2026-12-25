package com.ridepool.matching;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.zip.CRC32;
import org.springframework.stereotype.Component;

/**
 * Routes trips to matching partitions (docs/DESIGN.md section 8.4).
 *
 * <p>Trips that could match each other (same tenant, destinations in the same ~5 km geohash cell)
 * always land on the same partition, and each partition is owned by exactly one worker. So matching
 * for one area runs sequentially and two workers never race over the same trips.
 * CRC32 rather than String.hashCode: stable across JVMs and versions.
 */
@Component
public class Partitioner {

    public static final int GEOHASH_PRECISION = 5;
    public static final String STREAM_PREFIX = "rp:match:";
    public static final String DEAD_LETTER_STREAM = "rp:match:dlq";
    public static final String EVENTS_STREAM = "rp:events";
    public static final String CONSUMER_GROUP = "matchers";

    private final int partitions;

    public Partitioner(MatchingProperties props) {
        this.partitions = props.partitions();
    }

    public static String partitionKey(UUID tenantId, double destLat, double destLng) {
        return tenantId + ":" + Geohash.encode(destLat, destLng, GEOHASH_PRECISION);
    }

    public int partitionOf(String partitionKey) {
        CRC32 crc = new CRC32();
        crc.update(partitionKey.getBytes(StandardCharsets.UTF_8));
        return (int) (crc.getValue() % partitions);
    }

    public String streamFor(String partitionKey) {
        return stream(partitionOf(partitionKey));
    }

    public static String stream(int partition) {
        return STREAM_PREFIX + partition;
    }

    public int partitions() {
        return partitions;
    }
}
