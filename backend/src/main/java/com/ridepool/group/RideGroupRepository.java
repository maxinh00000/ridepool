package com.ridepool.group;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface RideGroupRepository extends JpaRepository<RideGroup, UUID> {

    Optional<RideGroup> findByIdAndTenantId(UUID id, UUID tenantId);

    /**
     * SELECT ... FOR UPDATE on the group row: concurrent joins to the same group run one after
     * another, so the last seat can never be given away twice.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from RideGroup g where g.id = :id and g.tenantId = :tenantId")
    Optional<RideGroup> findForUpdate(UUID id, UUID tenantId);

    /** Open groups of the tenant whose common window overlaps [from, to]. Uses ix_groups_tenant_open. */
    List<RideGroup> findTop50ByTenantIdAndStatusInAndWindowStartLessThanEqualAndWindowEndGreaterThanEqualOrderByWindowStartAsc(
            UUID tenantId, Collection<GroupStatus> statuses, Instant to, Instant from);

    List<RideGroup> findByIdInAndTenantIdOrderByWindowStartDesc(Collection<UUID> ids, UUID tenantId);

    /**
     * The next FORMING group whose confirmation deadline has passed, locked with SKIP LOCKED so
     * several sweeper instances (one per app node) each take a different group. Uses ix_groups_deadline.
     */
    @Query(value = """
            SELECT * FROM ride_groups
            WHERE status = 'FORMING' AND confirm_deadline <= :now
            ORDER BY confirm_deadline
            LIMIT 1
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    Optional<RideGroup> lockNextDue(Instant now);
}
