package com.ridepool.tenant;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TenantDomainRepository extends JpaRepository<TenantDomain, String> {

    List<TenantDomain> findByTenantIdOrderByDomain(UUID tenantId);
}
