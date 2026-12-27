package com.ridepool.safety;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** One person's report about another, made from a group they shared. */
@Entity
@Table(name = "user_reports")
public class UserReport {

    public enum Status { OPEN, DISMISSED, ACTIONED }

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(name = "reporter_id", nullable = false, updatable = false)
    private UUID reporterId;

    @Column(name = "reported_id", nullable = false, updatable = false)
    private UUID reportedId;

    @Column(name = "group_id", nullable = false, updatable = false)
    private UUID groupId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private ReportReason reason;

    @Column(updatable = false)
    private String details;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status = Status.OPEN;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "resolution_note")
    private String resolutionNote;

    protected UserReport() {}

    public UserReport(UUID tenantId, UUID reporterId, UUID reportedId, UUID groupId, ReportReason reason,
                      String details, Instant now) {
        this.id = UUID.randomUUID();
        this.tenantId = tenantId;
        this.reporterId = reporterId;
        this.reportedId = reportedId;
        this.groupId = groupId;
        this.reason = reason;
        this.details = details;
        this.createdAt = now;
    }

    void resolve(Status outcome, String note, Instant now) {
        if (status != Status.OPEN) throw new IllegalStateException("Report is already " + status);
        this.status = outcome;
        this.resolutionNote = note;
        this.resolvedAt = now;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getReporterId() { return reporterId; }
    public UUID getReportedId() { return reportedId; }
    public UUID getGroupId() { return groupId; }
    public ReportReason getReason() { return reason; }
    public String getDetails() { return details; }
    public Status getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getResolvedAt() { return resolvedAt; }
    public String getResolutionNote() { return resolutionNote; }
}
