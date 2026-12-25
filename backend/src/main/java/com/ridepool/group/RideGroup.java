package com.ridepool.group;

import com.ridepool.matching.GeoPoint;
import com.ridepool.matching.TimeWindow;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "ride_groups")
public class RideGroup {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private GroupStatus status;

    @Column(nullable = false)
    private int capacity;

    @Column(name = "seats_taken", nullable = false)
    private int seatsTaken;

    @Column(name = "dest_label")
    private String destLabel;

    @Column(name = "depart_at")
    private Instant departAt;

    @Column(name = "confirm_deadline")
    private Instant confirmDeadline;

    /** Common departure window of all members; shrinks as people join. */
    @Column(name = "window_start")
    private Instant windowStart;

    @Column(name = "window_end")
    private Instant windowEnd;

    @Column(name = "dest_lat")
    private Double destLat;

    @Column(name = "dest_lng")
    private Double destLng;

    /** Optimistic lock: concurrent joins on the same group cannot both succeed. */
    @Version
    private Long version; // wrapper: null means "new", so Spring Data persists instead of merging

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** The member who booked the cab and paid; everyone else pays them back. */
    @Column(name = "booked_by")
    private UUID bookedBy;

    @Column(name = "total_fare_paise")
    private Long totalFarePaise;

    @Column(name = "booked_at")
    private Instant bookedAt;

    protected RideGroup() {}

    public RideGroup(UUID tenantId, int capacity, String destLabel) {
        this.id = UUID.randomUUID();
        this.tenantId = tenantId;
        this.status = GroupStatus.OPEN;
        this.capacity = capacity;
        this.destLabel = destLabel;
        this.createdAt = Instant.now();
    }

    /** The only way to change status: rejects transitions the lifecycle does not allow. */
    public void transitionTo(GroupStatus target) {
        if (!status.canTransitionTo(target)) {
            throw new IllegalStateException("Group " + id + " cannot go from " + status + " to " + target);
        }
        this.status = target;
    }

    public void addSeats(int seats) {
        if (!status.acceptsMembers()) throw new IllegalStateException("Group " + id + " is " + status);
        if (seatsTaken + seats > capacity) throw new IllegalStateException("Group " + id + " is full");
        seatsTaken += seats;
    }

    public void removeSeats(int seats) {
        if (seats > seatsTaken) throw new IllegalStateException("Group " + id + " has only " + seatsTaken + " seats taken");
        seatsTaken -= seats;
    }

    public void setWindow(TimeWindow window) {
        this.windowStart = window.earliest();
        this.windowEnd = window.latest();
    }

    public TimeWindow window() {
        return new TimeWindow(windowStart, windowEnd);
    }

    public void setDestination(GeoPoint dest) {
        this.destLat = dest.lat();
        this.destLng = dest.lng();
    }

    /** LOCKED -> BOOKED: a member booked the cab for this fare. */
    public void book(UUID payer, long farePaise, Instant now) {
        transitionTo(GroupStatus.BOOKED);
        this.bookedBy = payer;
        this.totalFarePaise = farePaise;
        this.bookedAt = now;
    }

    /** The payer fixes a mistyped fare (only allowed while nobody has paid them yet). */
    public void correctFare(long farePaise) {
        if (status != GroupStatus.BOOKED) throw new IllegalStateException("Group " + id + " is not booked");
        this.totalFarePaise = farePaise;
    }

    public UUID getBookedBy() { return bookedBy; }
    public Long getTotalFarePaise() { return totalFarePaise; }
    public Instant getBookedAt() { return bookedAt; }
    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public GroupStatus getStatus() { return status; }
    public int getCapacity() { return capacity; }
    public int getSeatsTaken() { return seatsTaken; }
    public String getDestLabel() { return destLabel; }
    public Instant getDepartAt() { return departAt; }
    public Instant getConfirmDeadline() { return confirmDeadline; }
    public Instant getWindowStart() { return windowStart; }
    public Instant getWindowEnd() { return windowEnd; }
    public Double getDestLat() { return destLat; }
    public Double getDestLng() { return destLng; }
    public Long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }

    public void setDepartAt(Instant departAt) { this.departAt = departAt; }
    public void setConfirmDeadline(Instant confirmDeadline) { this.confirmDeadline = confirmDeadline; }
}
