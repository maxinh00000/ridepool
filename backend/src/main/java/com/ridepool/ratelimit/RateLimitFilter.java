package com.ridepool.ratelimit;

import static com.ridepool.ratelimit.RateLimitProperties.API_USER;
import static com.ridepool.ratelimit.RateLimitProperties.AUTH_IP;
import static com.ridepool.ratelimit.RateLimitProperties.OTP_IP;
import static com.ridepool.ratelimit.RateLimitProperties.TENANT;
import static com.ridepool.ratelimit.RateLimitProperties.TRIP_CREATE;
import static com.ridepool.ratelimit.RateLimitProperties.WRITE_USER;

import com.ridepool.common.RateLimitedException;
import com.ridepool.common.TenantContext;
import com.ridepool.ratelimit.RateLimiter.Bucket;
import com.ridepool.ratelimit.RateLimiter.Decision;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Applies the HTTP rate limits (docs/DESIGN.md section 13.1). Which buckets a request draws on:
 *
 * <table>
 *   <tr><th>Request</th><th>Buckets</th></tr>
 *   <tr><td>/auth/** and /admin/** (no user yet)</td><td>auth-ip, plus otp-ip for /auth/otp/**</td></tr>
 *   <tr><td>any authenticated call</td><td>api-user, tenant</td></tr>
 *   <tr><td>authenticated write, chat excepted</td><td>+ write-user</td></tr>
 *   <tr><td>POST /trips</td><td>+ trip-create</td></tr>
 * </table>
 * Chat messages have their own limit in ChatService, so it also covers messages sent over the WebSocket.
 *
 * <p>Runs after the security chain has verified the JWT (TenantContext is set) and before
 * IdempotencyFilter, so a refused request never claims an idempotency key and the client can retry
 * it later with the same key. Allowed responses carry RateLimit-Limit and RateLimit-Remaining for the
 * bucket closest to empty; a 429 also carries Retry-After.
 *
 * <p>The client address is {@code request.getRemoteAddr()}: in production Tomcat replaces it with the
 * X-Forwarded-For value set by Caddy, and trusts that header only from private-network proxies
 * (server.forward-headers-strategy: native), so a client cannot pick its own address. IPv6 addresses
 * are limited per /64, the block a single customer usually gets.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 100)
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Set<String> WRITES = Set.of("POST", "PUT", "PATCH", "DELETE");
    private static final Pattern CHAT_SEND = Pattern.compile("^/api/v1/groups/[^/]+/messages/?$");

    private final RateLimiter limiter;

    public RateLimitFilter(RateLimiter limiter) {
        this.limiter = limiter;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !limiter.enabled()
                || "OPTIONS".equals(request.getMethod())
                || !request.getRequestURI().startsWith("/api/v1/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        List<Bucket> buckets = bucketsFor(request);
        if (buckets.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        Decision d = limiter.tryAcquire(buckets);
        if (d.policy() != null) {
            response.setHeader("RateLimit-Limit", Integer.toString(d.limit()));
            response.setHeader("RateLimit-Remaining", Long.toString(d.remaining()));
        }
        if (d.allowed()) {
            chain.doFilter(request, response);
            return;
        }
        refuse(response, d, buckets);
    }

    List<Bucket> bucketsFor(HttpServletRequest request) {
        String path = request.getRequestURI();
        String method = request.getMethod();
        List<Bucket> buckets = new ArrayList<>(4);
        if (TenantContext.isSet()) {
            String user = TenantContext.userId().toString();
            buckets.add(new Bucket(API_USER, user));
            buckets.add(new Bucket(TENANT, TenantContext.tenantId().toString()));
            if (WRITES.contains(method) && !CHAT_SEND.matcher(path).matches()) {
                buckets.add(new Bucket(WRITE_USER, user));
            }
            if ("POST".equals(method) && (path.equals("/api/v1/trips") || path.equals("/api/v1/trips/"))) {
                buckets.add(new Bucket(TRIP_CREATE, user));
            }
        } else if (path.startsWith("/api/v1/auth/") || path.startsWith("/api/v1/admin/")) {
            String ip = clientKey(request.getRemoteAddr());
            buckets.add(new Bucket(AUTH_IP, ip));
            if (path.startsWith("/api/v1/auth/otp/")) buckets.add(new Bucket(OTP_IP, ip));
        }
        // Anything else without a user was already answered 401 by the security chain.
        return buckets;
    }

    private static void refuse(HttpServletResponse response, Decision d, List<Bucket> buckets) throws IOException {
        boolean signIn = buckets.stream().anyMatch(b -> b.policy().equals(OTP_IP) || b.policy().equals(AUTH_IP));
        String detail = (signIn ? "Too many sign-in attempts from your network" : "Too many requests")
                + "; please try again " + RateLimitedException.in(d.retryAfter()) + ".";
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(RateLimitedException.seconds(d.retryAfter())));
        response.setContentType("application/problem+json");
        String json = "{\"type\":\"about:blank\",\"title\":\"Too Many Requests\",\"status\":429,\"detail\":\""
                + detail + "\"}";
        response.getOutputStream().write(json.getBytes(StandardCharsets.UTF_8));
    }

    /** The address itself for IPv4, the /64 prefix for IPv6. */
    static String clientKey(String remoteAddr) {
        if (remoteAddr == null || remoteAddr.isBlank()) return "unknown";
        if (remoteAddr.indexOf(':') < 0) return remoteAddr;      // IPv4 literal
        try {
            InetAddress addr = InetAddress.getByName(remoteAddr); // a literal: no DNS lookup
            if (addr instanceof Inet6Address) {
                byte[] b = addr.getAddress();
                return HexFormat.of().formatHex(b, 0, 8) + "::/64";
            }
            return addr.getHostAddress();                         // IPv4-mapped IPv6
        } catch (UnknownHostException e) {
            return "unknown";
        }
    }
}
