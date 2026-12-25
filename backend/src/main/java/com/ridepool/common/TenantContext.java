package com.ridepool.common;

import java.util.UUID;

/**
 * Holds the tenant and user of the current request.
 *
 * <p>Always read the tenant from here (populated from the authenticated identity), never from a
 * request body: that is the first line of tenant isolation. See docs/DESIGN.md section 12.
 */
public final class TenantContext {

    private record Identity(UUID tenantId, UUID userId) {}

    private static final ThreadLocal<Identity> CURRENT = new ThreadLocal<>();

    private TenantContext() {}

    public static void set(UUID tenantId, UUID userId) {
        CURRENT.set(new Identity(tenantId, userId));
    }

    public static UUID tenantId() {
        return require().tenantId();
    }

    public static UUID userId() {
        return require().userId();
    }

    public static boolean isSet() {
        return CURRENT.get() != null;
    }

    public static void clear() {
        CURRENT.remove();
    }

    private static Identity require() {
        Identity id = CURRENT.get();
        if (id == null) {
            throw new UnauthenticatedException("No authenticated tenant/user for this request");
        }
        return id;
    }
}
