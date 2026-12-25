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

    List<TripRequest> findByGroupIdIn(Collection<UUID> groupIds);

    List<TripRequest> findByGroupId(UUID groupId);
}
