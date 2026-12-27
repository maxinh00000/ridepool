package com.ridepool.it;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

/** Thin test HTTP client that never throws on 4xx/5xx, so tests can assert on status codes. */
final class ApiClient {

    record Resp(int status, Object body, org.springframework.http.HttpHeaders headers) {
        @SuppressWarnings("unchecked")
        Map<String, Object> map() { return (Map<String, Object>) body; }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list() { return (List<Map<String, Object>>) body; }

        String str(String key) { return String.valueOf(map().get(key)); }
    }

    private final RestClient http;

    ApiClient(int port) {
        this.http = RestClient.builder().baseUrl("http://localhost:" + port).build();
    }

    Resp get(String path, String token) {
        return call(HttpMethod.GET, path, token, null, null);
    }

    Resp post(String path, String token, Object body) {
        return call(HttpMethod.POST, path, token, body, null);
    }

    Resp postAdmin(String path, String adminToken, Object body) {
        return call(HttpMethod.POST, path, null, body, adminToken);
    }

    Resp getAdmin(String path, String adminToken) {
        return call(HttpMethod.GET, path, null, null, adminToken);
    }

    Resp put(String path, String token, Object body) {
        return call(HttpMethod.PUT, path, token, body, null);
    }

    Resp patch(String path, String token, Object body) {
        return call(HttpMethod.PATCH, path, token, body, null);
    }

    Resp delete(String path, String token) {
        return call(HttpMethod.DELETE, path, token, null, null);
    }

    Resp postIdempotent(String path, String token, Object body, String idempotencyKey) {
        return call(HttpMethod.POST, path, token, body, null, Map.of("Idempotency-Key", idempotencyKey));
    }

    private Resp call(HttpMethod method, String path, String token, Object body, String adminToken) {
        return call(method, path, token, body, adminToken, Map.of());
    }

    private Resp call(HttpMethod method, String path, String token, Object body, String adminToken,
                      Map<String, String> headers) {
        RestClient.RequestBodySpec spec = http.method(method).uri(path).accept(MediaType.APPLICATION_JSON, MediaType.APPLICATION_PROBLEM_JSON);
        if (token != null) spec.header("Authorization", "Bearer " + token);
        if (adminToken != null) spec.header("X-Admin-Token", adminToken);
        headers.forEach(spec::header);
        if (body != null) spec.contentType(MediaType.APPLICATION_JSON).body(body);
        ResponseEntity<Object> res = spec.retrieve()
                .onStatus(s -> true, (req, r) -> { })
                .toEntity(Object.class);
        return new Resp(res.getStatusCode().value(), res.getBody(), res.getHeaders());
    }
}
