package com.ridepool.trip;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface TripRequestRepository extends JpaRepository<TripRequest, UUID> {

    List<TripRequest> findByTenantIdAndUserIdOrderByDepartEarliestDesc(UUID tenantId, UUID userId);

    Optional<TripRequest> findByIdAndTenantIdAndUserId(UUID id, UUID tenantId, UUID userId);

    /** Row lock on the caller's own trip. Lock order everywhere: group first, then trip (no deadlocks). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TripRequest t where t.id = :id and t.tenantId = :tenantId and t.userId = :userId")
    Optional<TripRequest> findOwnForUpdate(UUID id, UUID tenantId, UUID userId);

    /** System-side lock (matching worker, deadline sweeper), not scoped to a user. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TripRequest t where t.id = :id")
    Optional<TripRequest> findByIdForUpdate(UUID id);

    /**
     * Candidate partners for a trip (docs/DESIGN.md section 8.1): same tenant, still PENDING,
     * pickup and drop within the radii (PostGIS ST_DWithin on GiST indexes), overlapping departure
     * window (tstzrange && on a GiST index), same women-only setting, rider not suspended (their
     * trips are cancelled on suspension; this covers a trip created in the same instant).
     *
     * <p>FOR UPDATE SKIP LOCKED: rows another transaction is busy with are skipped instead of
     * waited on, so the worker never blocks behind a user's join and never double-assigns a trip.
     */
    @Query(value = """
            SELECT * FROM trip_requests c
            WHERE c.tenant_id = :tenantId
              AND c.status = 'PENDING'
              AND c.id <> :excludeId
              AND c.women_only = :womenOnly
              AND ST_DWithin(c.dest_geo,   ST_SetSRID(ST_MakePoint(:destLng, :destLat), 4326)::geography, :destRadiusM)
              AND ST_DWithin(c.origin_geo, ST_SetSRID(ST_MakePoint(:originLng, :originLat), 4326)::geography, :originRadiusM)
              AND c.depart_window && tstzrange(CAST(:earliest AS timestamptz), CAST(:latest AS timestamptz), '[]')
              AND NOT EXISTS (SELECT 1 FROM users u WHERE u.id = c.user_id AND u.suspended_at IS NOT NULL)
            ORDER BY c.depart_earliest, c.id
            LIMIT 50
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<TripRequest> lockCandidates(UUID tenantId, UUID excludeId, boolean womenOnly,
                                     double destLat, double destLng, double destRadiusM,
                                     double originLat, double originLng, double originRadiusM,
                                     java.time.Instant earliest, java.time.Instant latest);

    List<TripRequest> findByGroupIdIn(Collection<UUID> groupIds);

    List<TripRequest> findByGroupId(UUID groupId);

    List<TripRequest> findByUserIdAndStatus(UUID userId, TripStatus status);
}
