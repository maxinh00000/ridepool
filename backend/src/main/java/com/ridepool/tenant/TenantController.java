package com.ridepool.tenant;

import com.ridepool.common.TenantContext;
import com.ridepool.tenant.TenantService.TenantView;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class TenantController {

    public record CreateTenantRequest(String slug, String name, List<String> domains) {}

    private final TenantService service;
    private final String adminToken;

    public TenantController(TenantService service, @Value("${ridepool.platform.admin-token:}") String adminToken) {
        this.service = service;
        this.adminToken = adminToken;
    }

    @GetMapping("/api/v1/tenants/current")
    public TenantView current() {
        return service.get(TenantContext.tenantId());
    }

    /**
     * Platform-admin tenant creation, guarded by a shared secret header. Self-serve onboarding with
     * domain verification replaces this in a later milestone (docs/DESIGN.md section 12).
     */
    @PostMapping("/api/v1/admin/tenants")
    @ResponseStatus(HttpStatus.CREATED)
    public TenantView create(@RequestHeader(value = "X-Admin-Token", required = false) String token,
                             @RequestBody CreateTenantRequest request) {
        if (adminToken.isBlank() || token == null
                || !MessageDigest.isEqual(adminToken.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admin token required");
        }
        return service.create(request.slug(), request.name(), request.domains());
    }
}
