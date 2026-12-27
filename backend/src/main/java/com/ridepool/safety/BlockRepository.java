package com.ridepool.safety;

import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Who blocked whom (table user_blocks). Plain SQL: the reads here run inside matching, on every
 * candidate set, so they are single indexed queries returning just ids.
 *
 * <p>A block keeps two people apart <b>in both directions</b>: the blocked person cannot end up in a
 * group with the blocker either, otherwise they could still be matched into the blocker's ride.
 */
@Repository
public class BlockRepository {

    public record BlockedUser(UUID userId, String displayName, Instant blockedAt) {}

    private final NamedParameterJdbcTemplate jdbc;

    public BlockRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** True if it was new. */
    public boolean block(UUID tenantId, UUID blocker, UUID blocked) {
        return jdbc.update("""
                INSERT INTO user_blocks (tenant_id, blocker_id, blocked_id) VALUES (:t, :a, :b)
                ON CONFLICT DO NOTHING
                """, new MapSqlParameterSource().addValue("t", tenantId).addValue("a", blocker).addValue("b", blocked)) == 1;
    }

    public boolean unblock(UUID blocker, UUID blocked) {
        return jdbc.update("DELETE FROM user_blocks WHERE blocker_id = :a AND blocked_id = :b",
                new MapSqlParameterSource().addValue("a", blocker).addValue("b", blocked)) == 1;
    }

    /** The people this user has blocked, newest first (their own list; never who blocked them). */
    public List<BlockedUser> blockedBy(UUID blocker) {
        return jdbc.query("""
                SELECT b.blocked_id, u.display_name, b.created_at
                FROM user_blocks b JOIN users u ON u.id = b.blocked_id
                WHERE b.blocker_id = :a ORDER BY b.created_at DESC
                """, new MapSqlParameterSource("a", blocker),
                (rs, i) -> new BlockedUser(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getTimestamp(3).toInstant()));
    }

    /** Everyone this user must not share a group with: those they blocked and those who blocked them. */
    public Set<UUID> keepApartFrom(UUID userId) {
        return new HashSet<>(jdbc.queryForList("""
                SELECT blocked_id FROM user_blocks WHERE blocker_id = :u
                UNION
                SELECT blocker_id FROM user_blocks WHERE blocked_id = :u
                """, new MapSqlParameterSource("u", userId), UUID.class));
    }

    /**
     * Blocked pairs among a set of users, each as "smaller|larger" so the direction does not matter.
     * One query for a whole matching candidate set.
     */
    public Set<String> pairsAmong(Collection<UUID> userIds) {
        if (userIds.size() < 2) return Set.of();
        return new HashSet<>(jdbc.query("""
                SELECT blocker_id, blocked_id FROM user_blocks
                WHERE blocker_id IN (:ids) AND blocked_id IN (:ids)
                """, new MapSqlParameterSource("ids", userIds),
                (rs, i) -> pair(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class))));
    }

    public static String pair(UUID a, UUID b) {
        return a.compareTo(b) < 0 ? a + "|" + b : b + "|" + a;
    }
}
