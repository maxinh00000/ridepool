package com.ridepool.outbox;

import com.ridepool.matching.Partitioner;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes outbox rows to Redis Streams (docs/DESIGN.md section 10).
 *
 * <p>Delivery is at-least-once: rows are marked published in the same transaction that read them,
 * after the XADDs succeed. If Redis is down the transaction rolls back and the batch is retried.
 * If the process dies after XADD but before commit, the batch is published again, so every
 * consumer must be idempotent (the matching worker re-checks the trip's status).
 */
@Component
@ConditionalOnProperty(name = "ridepool.outbox.relay-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    static final int BATCH = 100;
    static final long EVENTS_STREAM_MAXLEN = 100_000;
    /** Events that (re)enter the matching pool. */
    static final Set<String> MATCHING_EVENTS = Set.of("trip.created", "trip.released");

    private final OutboxRepository outbox;
    private final StringRedisTemplate redis;
    private final Partitioner partitioner;
    private final TransactionTemplate tx;

    public OutboxRelay(OutboxRepository outbox, StringRedisTemplate redis, Partitioner partitioner, TransactionTemplate tx) {
        this.outbox = outbox;
        this.redis = redis;
        this.partitioner = partitioner;
        this.tx = tx;
    }

    @Scheduled(fixedDelayString = "${ridepool.outbox.poll-interval-ms:500}")
    public void poll() {
        try {
            int published;
            do {
                Integer n = tx.execute(status -> publishBatch());
                published = n == null ? 0 : n;
            } while (published == BATCH);
        } catch (RuntimeException e) {
            log.warn("Outbox relay batch failed, will retry: {}", e.getMessage());
        }
    }

    int publishBatch() {
        List<OutboxEvent> batch = outbox.lockNextBatch(BATCH);
        for (OutboxEvent e : batch) {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("eventId", e.getId().toString());
            fields.put("eventType", e.getEventType());
            fields.put("tenantId", e.getTenantId().toString());
            fields.put("aggregateType", e.getAggregateType());
            fields.put("aggregateId", e.getAggregateId().toString());
            fields.put("payload", e.getPayload());

            if (MATCHING_EVENTS.contains(e.getEventType()) && e.getPartitionKey() != null) {
                MapRecord<String, String, String> record =
                        StreamRecords.newRecord().in(partitioner.streamFor(e.getPartitionKey())).ofMap(fields);
                redis.opsForStream().add(record);
            }
            // Every event also goes to a capped general stream for notifications/analytics consumers.
            redis.opsForStream().add(StreamRecords.newRecord().in(Partitioner.EVENTS_STREAM).ofMap(fields));
            e.markPublished();
        }
        if (!batch.isEmpty()) {
            redis.opsForStream().trim(Partitioner.EVENTS_STREAM, EVENTS_STREAM_MAXLEN, true);
        }
        return batch.size();
    }
}
