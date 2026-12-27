package com.ridepool.notify;

import com.ridepool.matching.MatchingWorker;
import com.ridepool.matching.Partitioner;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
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
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads every domain event from {@code rp:events} as consumer group {@value #GROUP} and hands it to
 * the planner (docs/DESIGN.md section 10.2).
 *
 * <ul>
 *   <li>All nodes join the same consumer group, so Redis gives each event to one of them.</li>
 *   <li>An event is acknowledged only after its notification rows committed. A crash in between
 *       redelivers it, and the (event, user) unique key makes the second pass write nothing.</li>
 *   <li>Events a dead node left unacknowledged are claimed after {@code claimIdle}; an event that
 *       keeps failing goes to {@value #DEAD_LETTER} after {@code maxDeliveries}.</li>
 *   <li>Events older than {@code maxAge} are acknowledged unread: after an outage nobody wants a
 *       "you're matched" for a ride that has already left. The group is created at offset 0, so the
 *       first start reads the whole capped stream, and this check skips the old part of it.</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(name = "ridepool.notifications.enabled", havingValue = "true", matchIfMissing = true)
public class NotificationConsumer {

    public static final String GROUP = "notifier";
    public static final String DEAD_LETTER = "rp:notify:dlq";
    static final int READ_BATCH = 50;
    private static final Logger log = LoggerFactory.getLogger(NotificationConsumer.class);

    private final StringRedisTemplate redis;
    private final NotificationPlanner planner;
    private final NotificationProperties props;
    private final ObjectMapper json;
    private final Clock clock;
    private final String consumerName = "node-" + UUID.randomUUID();
    private volatile boolean groupReady;

    public NotificationConsumer(StringRedisTemplate redis, NotificationPlanner planner, NotificationProperties props,
                                ObjectMapper json, Clock clock) {
        this.redis = redis;
        this.planner = planner;
        this.props = props;
        this.json = json;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${ridepool.notifications.consumer-poll-interval-ms:500}")
    public void poll() {
        try {
            ensureGroup();
            StreamOperations<String, Object, Object> ops = redis.opsForStream();
            Consumer me = Consumer.from(GROUP, consumerName);
            String stream = Partitioner.EVENTS_STREAM;

            reclaimStale(ops);
            // Our own unacknowledged messages first (an earlier attempt failed), then new ones.
            process(ops.read(me, StreamReadOptions.empty().count(READ_BATCH), StreamOffset.create(stream, ReadOffset.from("0"))), ops);
            List<MapRecord<String, Object, Object>> fresh;
            do {
                fresh = ops.read(me, StreamReadOptions.empty().count(READ_BATCH), StreamOffset.create(stream, ReadOffset.lastConsumed()));
                process(fresh, ops);
            } while (fresh != null && fresh.size() == READ_BATCH);
        } catch (RuntimeException e) {
            if (mentions(e, "NOGROUP")) groupReady = false;   // Redis lost its data: recreate the group next round
            log.warn("Notification consumer round failed, will retry: {}", e.getMessage());
        }
    }

    private static boolean mentions(Throwable e, String text) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains(text)) return true;
        }
        return false;
    }

    private void process(List<MapRecord<String, Object, Object>> records, StreamOperations<String, Object, Object> ops) {
        if (records == null) return;
        for (MapRecord<String, Object, Object> r : records) {
            String id = r.getId().getValue();
            try {
                StreamEvent e = StreamEvent.parse(id, r.getValue(), json);
                if (Duration.between(e.publishedAt(), clock.instant()).compareTo(props.maxAge()) > 0) {
                    log.debug("Skipping {} {}: older than {}", e.eventType(), e.eventId(), props.maxAge());
                } else {
                    int n = planner.handle(e);
                    if (n > 0) log.info("{} {} -> {} notification(s)", e.eventType(), e.aggregateId(), n);
                }
                ops.acknowledge(Partitioner.EVENTS_STREAM, GROUP, r.getId());
            } catch (IllegalArgumentException malformed) {
                deadLetter(r, ops, "malformed: " + malformed.getMessage());
            } catch (RuntimeException ex) {
                // Not acknowledged: retried next round, or claimed by another node.
                log.warn("Notification planning for {} failed, will retry: {}", id, ex.getMessage());
            }
        }
    }

    private void reclaimStale(StreamOperations<String, Object, Object> ops) {
        String stream = Partitioner.EVENTS_STREAM;
        for (PendingMessage pm : ops.pending(stream, GROUP, Range.unbounded(), READ_BATCH)) {
            if (pm.getTotalDeliveryCount() >= props.maxDeliveries()) {
                List<MapRecord<String, Object, Object>> rs = ops.range(stream, Range.just(pm.getIdAsString()));
                if (rs != null && !rs.isEmpty()) deadLetter(rs.get(0), ops, "too many deliveries");
                else ops.acknowledge(stream, GROUP, pm.getId());   // trimmed away meanwhile
            } else if (!pm.getConsumerName().equals(consumerName)
                    && pm.getElapsedTimeSinceLastDelivery().compareTo(props.claimIdle()) >= 0) {
                ops.claim(stream, GROUP, consumerName, props.claimIdle(), pm.getId());
            }
        }
    }

    private void deadLetter(MapRecord<String, Object, Object> r, StreamOperations<String, Object, Object> ops, String reason) {
        Map<String, String> fields = new LinkedHashMap<>();
        r.getValue().forEach((k, v) -> fields.put(String.valueOf(k), String.valueOf(v)));
        fields.put("sourceId", r.getId().getValue());
        fields.put("reason", reason);
        ops.add(StreamRecords.newRecord().in(DEAD_LETTER).ofMap(fields));
        ops.acknowledge(Partitioner.EVENTS_STREAM, GROUP, r.getId());
        log.error("Moved event {} to {}: {}", r.getId(), DEAD_LETTER, reason);
    }

    /** XGROUP CREATE rp:events notifier 0 MKSTREAM, once per process; "already exists" is fine. */
    private void ensureGroup() {
        if (groupReady) return;
        try {
            redis.execute((RedisCallback<Object>) conn -> {
                conn.streamCommands().xGroupCreate(Partitioner.EVENTS_STREAM.getBytes(StandardCharsets.UTF_8),
                        GROUP, ReadOffset.from("0"), true);
                return null;
            });
        } catch (DataAccessException e) {
            if (!MatchingWorker.isBusyGroup(e)) throw e;
        }
        groupReady = true;
    }

    String consumerName() {
        return consumerName;
    }
}
