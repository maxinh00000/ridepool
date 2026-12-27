package com.ridepool.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * The platform-admin shared secret ({@code X-Admin-Token}). The admin API is not reachable from the
 * internet (Caddy answers 404); it is used from the server with docker compose exec + curl.
 */
@Component
public class AdminToken {

    public static final String HEADER = "X-Admin-Token";

    private final String token;

    public AdminToken(@Value("${ridepool.platform.admin-token:}") String token) {
        this.token = token;
    }

    /** Throws 403 unless the header matches (constant-time). An empty configured token disables the API. */
    public void require(String presented) {
        if (token.isBlank() || presented == null
                || !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), presented.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admin token required");
        }
    }
}
