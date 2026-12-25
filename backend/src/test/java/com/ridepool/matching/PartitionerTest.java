package com.ridepool.matching;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class PartitionerTest {

    private final Partitioner partitioner = new Partitioner(new MatchingProperties(true, 8, null, null, null));
    private final UUID tenant = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Test
    void geohashMatchesKnownValues() {
        // Reference values from the standard geohash algorithm.
        assertThat(Geohash.encode(57.64911, 10.40744, 11)).isEqualTo("u4pruydqqvj");
        assertThat(Geohash.encode(0, 0, 5)).isEqualTo("s0000");
    }

    @Test
    void nearbyDestinationsShareAPartitionKey() {
        // Airport terminals 1 and 2 are a few hundred metres apart: same ~5 km cell.
        String t1 = Partitioner.partitionKey(tenant, Fixtures.AIRPORT_T1.lat(), Fixtures.AIRPORT_T1.lng());
        String t2 = Partitioner.partitionKey(tenant, Fixtures.AIRPORT_T2.lat(), Fixtures.AIRPORT_T2.lng());
        assertThat(t1).isEqualTo(t2);
        assertThat(partitioner.partitionOf(t1)).isEqualTo(partitioner.partitionOf(t2));
    }

    @Test
    void partitionsAreStableAndInRange() {
        String key = Partitioner.partitionKey(tenant, Fixtures.MAJESTIC.lat(), Fixtures.MAJESTIC.lng());
        int p = partitioner.partitionOf(key);
        assertThat(p).isBetween(0, 7);
        assertThat(new Partitioner(new MatchingProperties(true, 8, null, null, null)).partitionOf(key)).isEqualTo(p);
        assertThat(partitioner.streamFor(key)).isEqualTo("rp:match:" + p);
    }

    @Test
    void sameDestinationInAnotherTenantIsADifferentKey() {
        UUID other = UUID.randomUUID();
        assertThat(Partitioner.partitionKey(other, 13.1989, 77.7068))
                .isNotEqualTo(Partitioner.partitionKey(tenant, 13.1989, 77.7068));
    }
}
