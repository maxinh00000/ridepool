package com.ridepool.fare;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/** One rider's share of a booked cab (table fare_splits). Amounts in integer paise. */
@Entity
@Table(name = "fare_splits")
@IdClass(FareShare.Key.class)
public class FareShare {

    public record Key(UUID groupId, UUID userId) implements Serializable {
        public Key() { this(null, null); }
    }

    @Id
    @Column(name = "group_id")
    private UUID groupId;

    @Id
    @Column(name = "user_id")
    private UUID userId;

    @Column(name = "amount_paise", nullable = false)
    private long amountPaise;

    @Column(nullable = false)
    private int seats;

    @Column(name = "paid_at")
    private Instant paidAt;

    @Column(name = "marked_by")
    private UUID markedBy;

    protected FareShare() {}

    public FareShare(UUID groupId, UUID userId, int seats, long amountPaise) {
        this.groupId = groupId;
        this.userId = userId;
        this.seats = seats;
        this.amountPaise = amountPaise;
    }

    public void markPaid(UUID by, Instant now) {
        if (paidAt == null) {
            paidAt = now;
            markedBy = by;
        }
    }

    public void markUnpaid() {
        paidAt = null;
        markedBy = null;
    }

    public void setAmountPaise(long amountPaise) { this.amountPaise = amountPaise; }

    public boolean isPaid() { return paidAt != null; }
    public UUID getGroupId() { return groupId; }
    public UUID getUserId() { return userId; }
    public long getAmountPaise() { return amountPaise; }
    public int getSeats() { return seats; }
    public Instant getPaidAt() { return paidAt; }
    public UUID getMarkedBy() { return markedBy; }
}
