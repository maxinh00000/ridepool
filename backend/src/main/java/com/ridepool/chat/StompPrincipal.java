package com.ridepool.chat;

import java.security.Principal;
import java.util.UUID;

/** Identity attached to a WebSocket session after its CONNECT frame presented a valid JWT. */
public record StompPrincipal(UUID tenantId, UUID userId) implements Principal {

    @Override
    public String getName() {
        return userId.toString();
    }
}
