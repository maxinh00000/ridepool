package com.ridepool.matching;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Consumes trip events from the partitions this node owns and runs matching (docs/DESIGN.md section 8.4).
 *
 * <ul>
 *   <li>Redis consumer group per partition stream; a message is XACKed only after matching committed.</li>
 *   <li>Messages left pending by a crashed node are claimed after {@code claimIdle} and retried.</li>
 *   <li>A message that keeps failing is moved to a dead-letter stream after {@code maxDeliveries}.</li>
 *   <li>Processing is idempotent (MatchingService re-checks the trip), so at-least-once delivery is safe.</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(name = "ridepool.matching.enabled", havingValue = "true", matchIfMissing = true)
public class MatchingWorker {

    private static final Logger log = LoggerFactory.getLogger(MatchingWorker.class);
    static final int READ_BATCH = 50;

    private final StringRedisTemplate redis;
    private final PartitionLeaseManager leases;
    private final MatchingService matching;
    private final MatchingProperties props;

    public MatchingWorker(StringRedisTemplate redis, PartitionLeaseManager leases, MatchingService matching,
                          MatchingProperties props) {
        this.redis = redis;
        this.leases = leases;
        this.matching = matching;
        this.props = props;
    }

    @Scheduled(fixedDelayString = "${ridepool.matching.poll-interval-ms:250}")
    public void poll() {
        for (int partition : leases.ownedPartitions()) {
            try {
                drain(partition);
            } catch (RuntimeException e) {
                log.warn("Matching partition {} failed this round: {}", partition, e.getMessage());
            }
        }
    }

    private void drain(int partition) {
        String stream = Partitioner.stream(partition);
        ensureGroup(stream);
        StreamOperations<String, Object, Object> ops = redis.opsForStream();
        Consumer me = Consumer.from(Partitioner.CONSUMER_GROUP, leases.nodeId());

        reclaimStale(stream, ops);

        // Our own pending first (delivered before but not acked, e.g. a failed attempt), then new ones.
        List<MapRecord<String, Object, Object>> pending =
                ops.read(me, StreamReadOptions.empty().count(READ_BATCH), StreamOffset.create(stream, ReadOffset.from("0")));
        process(stream, pending, ops);

        List<MapRecord<String, Object, Object>> fresh =
                ops.read(me, StreamReadOptions.empty().count(READ_BATCH), StreamOffset.create(stream, ReadOffset.lastConsumed()));
        process(stream, fresh, ops);
    }

    private void process(String stream, List<MapRecord<String, Object, Object>> records,
                         StreamOperations<String, Object, Object> ops) {
        if (records == null) return;
        for (MapRecord<String, Object, Object> r : records) {
            Map<Object, Object> f = r.getValue();
            try {
                UUID tripId = UUID.fromString(String.valueOf(f.get("aggregateId")));
                MatchingService.Outcome outcome = matching.match(tripId);
                log.debug("Trip {} -> {}", tripId, outcome);
                ops.acknowledge(stream, Partitioner.CONSUMER_GROUP, r.getId());
            } catch (IllegalArgumentException badMessage) {
                deadLetter(stream, r, ops, "unparseable: " + badMessage.getMessage());
            } catch (RuntimeException e) {
                // Not acked: stays pending and is retried next round (or claimed by another node).
                log.warn("Matching {} failed, will retry: {}", r.getId(), e.getMessage());
            }
        }
    }

    /** Take over messages a dead consumer left pending, or dead-letter ones that keep failing. */
    private void reclaimStale(String stream, StreamOperations<String, Object, Object> ops) {
        PendingMessages stale = ops.pending(stream, Partitioner.CONSUMER_GROUP, Range.unbounded(), READ_BATCH);
        for (PendingMessage pm : stale) {
            if (pm.getTotalDeliveryCount() >= props.maxDeliveries()) {
                List<MapRecord<String, Object, Object>> rs = ops.range(stream, Range.just(pm.getIdAsString()));
                if (rs != null && !rs.isEmpty()) deadLetter(stream, rs.get(0), ops, "too many deliveries");
                else ops.acknowledge(stream, Partitioner.CONSUMER_GROUP, pm.getId());
            } else if (!pm.getConsumerName().equals(leases.nodeId())
                    && pm.getElapsedTimeSinceLastDelivery().compareTo(props.claimIdle()) >= 0) {
                ops.claim(stream, Partitioner.CONSUMER_GROUP, leases.nodeId(), props.claimIdle(), pm.getId());
            }
        }
    }

    private void deadLetter(String stream, MapRecord<String, Object, Object> r,
                            StreamOperations<String, Object, Object> ops, String reason) {
        Map<String, String> fields = new java.util.LinkedHashMap<>();
        r.getValue().forEach((k, v) -> fields.put(String.valueOf(k), String.valueOf(v)));
        fields.put("sourceStream", stream);
        fields.put("sourceId", r.getId().getValue());
        fields.put("reason", reason);
        ops.add(StreamRecords.newRecord().in(Partitioner.DEAD_LETTER_STREAM).ofMap(fields));
        ops.acknowledge(stream, Partitioner.CONSUMER_GROUP, r.getId());
        log.error("Moved {} from {} to the dead-letter stream: {}", r.getId(), stream, reason);
    }

    /** XGROUP CREATE ... 0 MKSTREAM, ignoring "group already exists". */
    private void ensureGroup(String stream) {
        try {
            redis.execute((org.springframework.data.redis.core.RedisCallback<Object>) conn -> {
                conn.streamCommands().xGroupCreate(stream.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        Partitioner.CONSUMER_GROUP, ReadOffset.from("0"), true);
                return null;
            });
        } catch (DataAccessException e) {
            // Spring wraps the Redis reply ("Error in execution"); the BUSYGROUP text is on the root cause.
            if (!isBusyGroup(e)) throw e;
        }
    }

    public static boolean isBusyGroup(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains("BUSYGROUP")) return true;
        }
        return false;
    }
}
