package com.ridepool.notify;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * An outbox event as the relay wrote it to {@code rp:events}. {@code publishedAt} comes from the
 * stream entry ID ({@code <ms>-<seq>}), so the age check needs no extra field.
 */
public record StreamEvent(UUID eventId, String eventType, UUID tenantId, String aggregateType, UUID aggregateId,
                          JsonNode payload, Instant publishedAt) {

    /** @throws IllegalArgumentException if a field is missing or malformed: the message can never succeed */
    static StreamEvent parse(String entryId, Map<?, ?> fields, ObjectMapper json) {
        try {
            long ms = Long.parseLong(entryId.substring(0, entryId.indexOf('-')));
            return new StreamEvent(
                    UUID.fromString(required(fields, "eventId")),
                    required(fields, "eventType"),
                    UUID.fromString(required(fields, "tenantId")),
                    required(fields, "aggregateType"),
                    UUID.fromString(required(fields, "aggregateId")),
                    json.readTree(required(fields, "payload")),
                    Instant.ofEpochMilli(ms));
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Malformed event " + entryId + ": " + e.getMessage(), e);
        }
    }

    /** A UUID field of the payload, if present and well-formed. */
    Optional<UUID> uuid(String field) {
        JsonNode n = payload == null ? null : payload.get(field);
        if (n == null || !n.isString()) return Optional.empty();
        try {
            return Optional.of(UUID.fromString(n.asString()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static String required(Map<?, ?> fields, String name) {
        Object v = fields.get(name);
        if (v == null) throw new IllegalArgumentException("Event is missing " + name);
        return String.valueOf(v);
    }
}
