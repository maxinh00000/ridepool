package com.ridepool.auth;

import com.ridepool.common.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Copies the tenant and user from the verified JWT into {@link TenantContext}. Runs after bearer
 * authentication, so only cryptographically verified claims ever reach the services.
 * Registered only inside the security chain (not a @Component, to avoid running twice).
 */
public class TenantContextFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        try {
            if (auth instanceof JwtAuthenticationToken jwt) {
                TenantContext.set(UUID.fromString(jwt.getToken().getClaimAsString(TokenService.CLAIM_TENANT)),
                        UUID.fromString(jwt.getToken().getSubject()));
            }
            chain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }
}
