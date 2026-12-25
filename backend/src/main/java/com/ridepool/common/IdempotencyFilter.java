package com.ridepool.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * Idempotency-Key support for unsafe requests (docs/DESIGN.md section 8.5).
 *
 * <p>A mobile client on a flaky network may send the same POST twice. With an
 * {@code Idempotency-Key} header, the first request runs and its response is stored; a retry with
 * the same key gets the stored response replayed (header {@code Idempotent-Replayed: true}) and the
 * action does not happen twice. Keys are scoped to (tenant, user) and kept for 24 hours.
 *
 * <ul>
 *   <li>The key is claimed with INSERT ... ON CONFLICT DO NOTHING before running, so two concurrent
 *       requests with one key cannot both run: the second gets 409 while the first is in progress.</li>
 *   <li>The same key with a different body is a client bug: 422.</li>
 *   <li>5xx responses are not stored (the key is freed), so a retry after a server error runs again.</li>
 * </ul>
 * Runs inside the security filter chain's TenantContextFilter, so the caller is already known.
 */
@Component
public class IdempotencyFilter extends OncePerRequestFilter {

    public static final String HEADER = "Idempotency-Key";
    static final int IN_PROGRESS = 0;
    static final int MAX_KEY_LENGTH = 200;
    static final Duration RETENTION = Duration.ofHours(24);

    private final JdbcTemplate jdbc;

    public IdempotencyFilter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod())
                || request.getHeader(HEADER) == null
                || !request.getRequestURI().startsWith("/api/v1/")
                || request.getRequestURI().startsWith("/api/v1/auth/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!TenantContext.isSet()) {          // unauthenticated: let security answer 401 as usual
            chain.doFilter(request, response);
            return;
        }
        String key = request.getHeader(HEADER).strip();
        if (key.isEmpty() || key.length() > MAX_KEY_LENGTH) {
            problem(response, HttpStatus.BAD_REQUEST, "Idempotency-Key must be 1-" + MAX_KEY_LENGTH + " characters");
            return;
        }
        UUID tenantId = TenantContext.tenantId();
        UUID userId = TenantContext.userId();
        byte[] body = request.getInputStream().readAllBytes();
        String requestHash = hash(request.getMethod() + " " + request.getRequestURI() + "\n", body);

        int claimed = jdbc.update("""
                INSERT INTO idempotency_keys (key, tenant_id, user_id, request_hash, response_code)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, key, tenantId, userId, requestHash, IN_PROGRESS);

        if (claimed == 0) {
            replayOrReject(key, tenantId, userId, requestHash, response);
            return;
        }

        ContentCachingResponseWrapper captured = new ContentCachingResponseWrapper(response);
        boolean stored = false;
        try {
            chain.doFilter(new CachedBodyRequest(request, body), captured);
            int status = captured.getStatus();
            if (status < 500) {
                jdbc.update("""
                        UPDATE idempotency_keys
                        SET response_code = ?, response_body = ?, response_content_type = ?
                        WHERE tenant_id = ? AND user_id = ? AND key = ?
                        """, status, new String(captured.getContentAsByteArray(), StandardCharsets.UTF_8),
                        captured.getContentType(), tenantId, userId, key);
                stored = true;
            }
        } finally {
            if (!stored) {
                jdbc.update("DELETE FROM idempotency_keys WHERE tenant_id = ? AND user_id = ? AND key = ?",
                        tenantId, userId, key);
            }
            captured.copyBodyToResponse();
        }
    }

    private void replayOrReject(String key, UUID tenantId, UUID userId, String requestHash,
                                HttpServletResponse response) throws IOException {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT request_hash, response_code, response_body, response_content_type
                FROM idempotency_keys WHERE tenant_id = ? AND user_id = ? AND key = ?
                """, tenantId, userId, key);
        if (rows.isEmpty()) {   // freed by a failed first attempt in the meantime
            problem(response, HttpStatus.CONFLICT, "Request with this Idempotency-Key failed, please retry");
            return;
        }
        Map<String, Object> row = rows.get(0);
        if (!requestHash.equals(row.get("request_hash"))) {
            problem(response, HttpStatus.UNPROCESSABLE_CONTENT, "Idempotency-Key was already used for a different request");
            return;
        }
        int code = ((Number) row.get("response_code")).intValue();
        if (code == IN_PROGRESS) {
            problem(response, HttpStatus.CONFLICT, "A request with this Idempotency-Key is still in progress");
            return;
        }
        response.setStatus(code);
        response.setHeader("Idempotent-Replayed", "true");
        Object type = row.get("response_content_type");
        if (type != null) response.setContentType(type.toString());
        Object body = row.get("response_body");
        if (body != null) response.getOutputStream().write(body.toString().getBytes(StandardCharsets.UTF_8));
    }

    @Scheduled(fixedDelayString = "PT1H")
    public void purgeExpired() {
        jdbc.update("DELETE FROM idempotency_keys WHERE created_at < now() - make_interval(secs => ?)",
                (double) RETENTION.toSeconds());
    }

    private static void problem(HttpServletResponse response, HttpStatus status, String detail) throws IOException {
        response.setStatus(status.value());
        response.setContentType("application/problem+json");
        String json = "{\"type\":\"about:blank\",\"title\":\"" + status.getReasonPhrase() + "\",\"status\":"
                + status.value() + ",\"detail\":\"" + detail.replace("\"", "'") + "\"}";
        response.getOutputStream().write(json.getBytes(StandardCharsets.UTF_8));
    }

    private static String hash(String prefix, byte[] body) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(prefix.getBytes(StandardCharsets.UTF_8));
            md.update(body);
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Lets the controller read a body this filter already consumed. */
    private static final class CachedBodyRequest extends HttpServletRequestWrapper {
        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override public int read() { return in.read(); }
                @Override public int read(byte[] b, int off, int len) { return in.read(b, off, len); }
                @Override public boolean isFinished() { return in.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException(); }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
