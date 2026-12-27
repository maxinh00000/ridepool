package com.ridepool.safety;

import com.ridepool.common.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Refuses requests from a user suspended after their access token was issued (see
 * {@link SuspensionMarker}). Runs after JWT verification and before rate limiting, so a suspended
 * user's requests cost one Redis lookup and nothing else.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 200)
public class SuspensionFilter extends OncePerRequestFilter {

    static final String DETAIL = "Your account is suspended. Contact your organization's RidePool admin.";

    private final SuspensionMarker marker;

    public SuspensionFilter(SuspensionMarker marker) {
        this.marker = marker;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/v1/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (TenantContext.isSet() && marker.isSuspended(TenantContext.userId())) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/problem+json");
            String json = "{\"type\":\"about:blank\",\"title\":\"Forbidden\",\"status\":403,\"detail\":\"" + DETAIL + "\"}";
            response.getOutputStream().write(json.getBytes(StandardCharsets.UTF_8));
            return;
        }
        chain.doFilter(request, response);
    }
}
