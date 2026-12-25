package com.ridepool.tenant;

import com.ridepool.common.NotFoundException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TenantService {

    private static final Pattern SLUG = Pattern.compile("[a-z0-9](?:[a-z0-9-]{1,38}[a-z0-9])");
    private static final Pattern DOMAIN = Pattern.compile("(?=.{4,253}$)([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}");

    public record TenantView(UUID id, String slug, String name, String plan, List<String> domains) {}

    private final TenantRepository tenants;
    private final TenantDomainRepository domains;

    public TenantService(TenantRepository tenants, TenantDomainRepository domains) {
        this.tenants = tenants;
        this.domains = domains;
    }

    /** Creates a tenant that owns the given email domains. Domain ownership checks come with self-serve onboarding. */
    @Transactional
    public TenantView create(String slug, String name, List<String> rawDomains) {
        String cleanSlug = slug == null ? "" : slug.trim().toLowerCase(Locale.ROOT);
        if (!SLUG.matcher(cleanSlug).matches()) {
            throw new IllegalArgumentException("Slug must be 3-40 chars of a-z, 0-9 and '-'");
        }
        if (name == null || name.isBlank() || name.length() > 120) {
            throw new IllegalArgumentException("Name is required (max 120 chars)");
        }
        if (rawDomains == null || rawDomains.isEmpty()) {
            throw new IllegalArgumentException("At least one email domain is required");
        }
        List<String> clean = rawDomains.stream().map(d -> d.trim().toLowerCase(Locale.ROOT)).distinct().toList();
        for (String d : clean) {
            if (!DOMAIN.matcher(d).matches()) throw new IllegalArgumentException("Invalid domain: " + d);
            if (domains.existsById(d)) throw new IllegalStateException("Domain already belongs to another tenant: " + d);
        }
        if (tenants.existsBySlug(cleanSlug)) throw new IllegalStateException("Slug already taken: " + cleanSlug);

        Tenant tenant = tenants.save(new Tenant(cleanSlug, name.trim()));
        clean.forEach(d -> domains.save(new TenantDomain(d, tenant.getId())));
        return new TenantView(tenant.getId(), tenant.getSlug(), tenant.getName(), tenant.getPlan(), clean);
    }

    @Transactional(readOnly = true)
    public TenantView get(UUID tenantId) {
        Tenant t = tenants.findById(tenantId).orElseThrow(() -> new NotFoundException("Tenant not found"));
        List<String> ds = domains.findByTenantIdOrderByDomain(tenantId).stream().map(TenantDomain::getDomain).toList();
        return new TenantView(t.getId(), t.getSlug(), t.getName(), t.getPlan(), ds);
    }

    /** Which tenant owns this email address, by its domain. */
    @Transactional(readOnly = true)
    public Optional<UUID> tenantForEmail(String normalizedEmail) {
        int at = normalizedEmail.lastIndexOf('@');
        if (at < 0) return Optional.empty();
        return domains.findById(normalizedEmail.substring(at + 1)).map(TenantDomain::getTenantId);
    }
}
