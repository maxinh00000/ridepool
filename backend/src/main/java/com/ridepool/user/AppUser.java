package com.ridepool.user;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "users")
public class AppUser {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(nullable = false, updatable = false)
    private String email;

    @Column(name = "display_name", nullable = false)
    private String displayName;

    private String gender;

    /** Revealed to group members only once a group is LOCKED (milestone 2). */
    private String phone;

    /** UPI ID (VPA) co-riders pay to when this user books the cab. */
    @Column(name = "upi_id")
    private String upiId;

    /** Matches, confirmations and fare updates by email. Sign-in codes are always sent. */
    @Column(name = "email_notifications", nullable = false)
    private boolean emailNotifications = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "suspended_at")
    private Instant suspendedAt;

    @Column(name = "suspended_reason")
    private String suspendedReason;

    protected AppUser() {}

    public AppUser(UUID tenantId, String email, String displayName) {
        this.id = UUID.randomUUID();
        this.tenantId = tenantId;
        this.email = email;
        this.displayName = displayName;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public String getEmail() { return email; }
    public String getDisplayName() { return displayName; }
    public String getGender() { return gender; }
    public String getPhone() { return phone; }
    public String getUpiId() { return upiId; }
    public Instant getCreatedAt() { return createdAt; }
    public boolean isEmailNotifications() { return emailNotifications; }
    public Instant getSuspendedAt() { return suspendedAt; }
    public String getSuspendedReason() { return suspendedReason; }
    public boolean isSuspended() { return suspendedAt != null; }

    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public void setPhone(String phone) { this.phone = phone; }
    public void setUpiId(String upiId) { this.upiId = upiId; }
    public void setEmailNotifications(boolean on) { this.emailNotifications = on; }

    /** Only through safety.SuspensionService, which also revokes sessions and takes the user out of groups. */
    public void suspend(Instant at, String reason) {
        this.suspendedAt = at;
        this.suspendedReason = reason;
    }

    public void unsuspend() {
        this.suspendedAt = null;
        this.suspendedReason = null;
    }
}
