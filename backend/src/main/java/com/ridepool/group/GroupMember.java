package com.ridepool.group;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/**
 * A trip's seat in a group. The table's UNIQUE(trip_request_id) constraint guarantees a trip is
 * in at most one group, whatever the application code does.
 */
@Entity
@Table(name = "group_members")
public class GroupMember {

    @Embeddable
    public record Key(
            @Column(name = "group_id") UUID groupId,
            @Column(name = "trip_request_id") UUID tripRequestId) implements Serializable {}

    @EmbeddedId
    private Key id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "joined_at", nullable = false, updatable = false)
    private Instant joinedAt;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    protected GroupMember() {}

    public GroupMember(UUID groupId, UUID tripRequestId, UUID userId) {
        this.id = new Key(groupId, tripRequestId);
        this.userId = userId;
        this.joinedAt = Instant.now();
    }

    public void confirm(Instant now) {
        if (confirmedAt == null) confirmedAt = now;
    }

    public boolean isConfirmed() {
        return confirmedAt != null;
    }

    public Key getId() { return id; }
    public UUID getGroupId() { return id.groupId(); }
    public UUID getTripRequestId() { return id.tripRequestId(); }
    public UUID getUserId() { return userId; }
    public Instant getJoinedAt() { return joinedAt; }
    public Instant getConfirmedAt() { return confirmedAt; }
}
