package com.ridepool.matching;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentSkipListSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Decides which matching partitions this node owns (docs/DESIGN.md section 8.4).
 *
 * <ul>
 *   <li>Each partition has a lease key {@code rp:lease:{p}} = nodeId with a TTL. Only the holder consumes it.</li>
 *   <li>Every node heartbeats into {@code rp:nodes} (a sorted set scored by time). Live nodes = recent heartbeats.</li>
 *   <li>Fair share = ceil(partitions / liveNodes). A node above its share releases leases; below it, it
 *       acquires free ones. When a node dies its leases expire and the others pick them up.</li>
 * </ul>
 * Renew and release are compare-and-set Lua scripts, so a node can never extend or delete a lease
 * that already passed to someone else.
 */
@Component
@ConditionalOnProperty(name = "ridepool.matching.enabled", havingValue = "true", matchIfMissing = true)
public class PartitionLeaseManager {

    private static final Logger log = LoggerFactory.getLogger(PartitionLeaseManager.class);
    static final String NODES_KEY = "rp:nodes";

    private static final DefaultRedisScript<Long> RENEW = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end",
            Long.class);
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final MatchingProperties props;
    private final String nodeId = UUID.randomUUID().toString();
    private final Set<Integer> owned = new ConcurrentSkipListSet<>();

    public PartitionLeaseManager(StringRedisTemplate redis, MatchingProperties props) {
        this.redis = redis;
        this.props = props;
    }

    public String nodeId() {
        return nodeId;
    }

    public Set<Integer> ownedPartitions() {
        return Set.copyOf(owned);
    }

    static String leaseKey(int partition) {
        return "rp:lease:" + partition;
    }

    /** Keep this well under the lease TTL (default a third of it) so a healthy node always renews in time. */
    @Scheduled(fixedDelayString = "${ridepool.matching.rebalance-interval-ms:5000}")
    public void rebalance() {
        try {
            long now = System.currentTimeMillis();
            long ttl = props.leaseTtl().toMillis();
            redis.opsForZSet().add(NODES_KEY, nodeId, now);
            redis.opsForZSet().removeRangeByScore(NODES_KEY, 0, now - ttl);
            Long live = redis.opsForZSet().count(NODES_KEY, now - ttl, Double.MAX_VALUE);
            int liveNodes = live == null || live < 1 ? 1 : live.intValue();
            int share = (int) Math.ceil((double) props.partitions() / liveNodes);

            // Renew what we hold; forget leases we lost (e.g. after a long GC pause).
            for (Integer p : new TreeSet<>(owned)) {
                Long ok = redis.execute(RENEW, List.of(leaseKey(p)), nodeId, String.valueOf(ttl));
                if (ok == null || ok == 0) owned.remove(p);
            }
            // Give back extras so a newly started node gets its share.
            while (owned.size() > share) {
                Integer p = ((ConcurrentSkipListSet<Integer>) owned).last();
                redis.execute(RELEASE, List.of(leaseKey(p)), nodeId);
                owned.remove(p);
            }
            // Take free partitions up to our share.
            for (int p = 0; p < props.partitions() && owned.size() < share; p++) {
                if (owned.contains(p)) continue;
                Boolean got = redis.opsForValue().setIfAbsent(leaseKey(p), nodeId, Duration.ofMillis(ttl));
                if (Boolean.TRUE.equals(got)) owned.add(p);
            }
        } catch (RuntimeException e) {
            // Redis unreachable: we cannot prove we still own anything, so stop consuming.
            owned.clear();
            log.warn("Lease rebalance failed, dropped all partitions: {}", e.getMessage());
        }
    }
}
