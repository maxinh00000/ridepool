package com.ridepool.tenant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** An email domain owned by a tenant. The primary key makes each domain belong to one tenant only. */
@Entity
@Table(name = "tenant_domains")
public class TenantDomain {

    @Id
    private String domain;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected TenantDomain() {}

    public TenantDomain(String domain, UUID tenantId) {
        this.domain = domain;
        this.tenantId = tenantId;
        this.createdAt = Instant.now();
    }

    public String getDomain() { return domain; }
    public UUID getTenantId() { return tenantId; }
}
