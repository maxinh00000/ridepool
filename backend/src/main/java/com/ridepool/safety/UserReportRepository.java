package com.ridepool.safety;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface UserReportRepository extends JpaRepository<UserReport, UUID> {

    boolean existsByReporterIdAndReportedIdAndStatus(UUID reporterId, UUID reportedId, UserReport.Status status);

    @Query("""
            select count(distinct r.reporterId) from UserReport r
            where r.reportedId = :reportedId and r.status = com.ridepool.safety.UserReport.Status.OPEN
              and r.createdAt >= :since
            """)
    long countOpenReporters(UUID reportedId, Instant since);

    List<UserReport> findByTenantIdAndStatusOrderByCreatedAtAsc(UUID tenantId, UserReport.Status status);

    List<UserReport> findByStatusOrderByCreatedAtAsc(UserReport.Status status);

    long countByReportedId(UUID reportedId);

    @Modifying
    @Query("""
            update UserReport r set r.status = :outcome, r.resolvedAt = :now, r.resolutionNote = :note
            where r.reportedId = :reportedId and r.status = com.ridepool.safety.UserReport.Status.OPEN
            """)
    int resolveAllOpen(UUID reportedId, UserReport.Status outcome, Instant now, String note);
}
