package com.bilet.support;

import com.bilet.common.api.Role;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class ApiClient {

    private final String baseUrl;
    private final MutableClock clock;
    private final byte[] jwtSecret;
    private final JsonMapper jsonMapper;
    private final HttpClient http;
    private final UUID userId;
    private final Role role;
    private final String explicitToken;
    private final Duration drift;
    private final Map<String, String> extraHeaders;

    public ApiClient(int port, MutableClock clock, String jwtSecret, JsonMapper jsonMapper) {
        this("http://127.0.0.1:" + port, clock, jwtSecret.getBytes(StandardCharsets.UTF_8),
                jsonMapper, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
                null, null, null, null, Map.of());
    }

    private ApiClient(
            String baseUrl,
            MutableClock clock,
            byte[] jwtSecret,
            JsonMapper jsonMapper,
            HttpClient http,
            UUID userId,
            Role role,
            String explicitToken,
            Duration drift,
            Map<String, String> extraHeaders) {
        this.baseUrl = baseUrl;
        this.clock = clock;
        this.jwtSecret = jwtSecret;
        this.jsonMapper = jsonMapper;
        this.http = http;
        this.userId = userId;
        this.role = role;
        this.explicitToken = explicitToken;
        this.drift = drift;
        this.extraHeaders = Map.copyOf(extraHeaders);
    }

    public ApiClient anonymous() {
        return new ApiClient(baseUrl, clock, jwtSecret, jsonMapper, http, null, null, null, drift, extraHeaders);
    }

    public ApiClient asUser(UUID id) {
        return new ApiClient(baseUrl, clock, jwtSecret, jsonMapper, http, id, Role.USER, null, drift, extraHeaders);
    }

    public ApiClient asAdmin(UUID id) {
        return new ApiClient(baseUrl, clock, jwtSecret, jsonMapper, http, id, Role.ADMIN, null, drift, extraHeaders);
    }

    public ApiClient withToken(String token) {
        return new ApiClient(baseUrl, clock, jwtSecret, jsonMapper, http, null, null, token, drift, extraHeaders);
    }

    public ApiClient withDrift(Duration offset) {
        return new ApiClient(baseUrl, clock, jwtSecret, jsonMapper, http, userId, role, explicitToken, offset, extraHeaders);
    }

    public ApiClient withHeader(String name, String value) {
        Map<String, String> merged = new LinkedHashMap<>(extraHeaders);
        merged.put(name, value);
        return new ApiClient(baseUrl, clock, jwtSecret, jsonMapper, http, userId, role, explicitToken, drift, merged);
    }

    public String signToken(UUID id, Role tokenRole) {
        Instant now = clock.instant();
        return signToken(id, tokenRole, "bilet", now, now.plus(Duration.ofMinutes(60)));
    }

    public String signToken(UUID id, Role tokenRole, String issuer, Instant issuedAt, Instant expiresAt) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(id.toString())
                    .issuer(issuer)
                    .claim("role", tokenRole.name())
                    .issueTime(Date.from(issuedAt))
                    .expirationTime(Date.from(expiresAt))
                    .build();
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner(jwtSecret));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("Failed to sign test JWT", e);
        }
    }

    public ApiResponse get(String path) {
        return send("GET", path, null);
    }

    public ApiResponse delete(String path) {
        return send("DELETE", path, null);
    }

    public ApiResponse post(String path, Object body) {
        return send("POST", path, body == null ? null : jsonMapper.writeValueAsString(body));
    }

    public ApiResponse put(String path, Object body) {
        return send("PUT", path, body == null ? null : jsonMapper.writeValueAsString(body));
    }

    public ApiResponse postRaw(String path, String rawJson) {
        return send("POST", path, rawJson);
    }

    public ApiResponse send(String method, String path, String rawBody) {
        HttpRequest.Builder req = HttpRequest.newBuilder()
                .uri(URI.create(resolveUrl(path)))
                .timeout(Duration.ofSeconds(30));
        if (rawBody != null) {
            req.header("Content-Type", "application/json");
            req.method(method, HttpRequest.BodyPublishers.ofString(rawBody, StandardCharsets.UTF_8));
        } else {
            req.method(method, HttpRequest.BodyPublishers.noBody());
        }
        String token = resolveToken();
        if (token != null) {
            req.header("Authorization", "Bearer " + token);
        }
        if (drift != null) {
            req.header(ClockDriftFilter.HEADER, drift.toString());
        }
        for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
            req.header(entry.getKey(), entry.getValue());
        }
        try {
            HttpResponse<String> response = http.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new ApiResponse(response.statusCode(), response.body(), response.headers().map(), jsonMapper);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("HTTP request interrupted", e);
        }
    }

    private String resolveToken() {
        if (explicitToken != null) {
            return explicitToken;
        }
        if (userId != null && role != null) {
            return signToken(userId, role);
        }
        return null;
    }

    private String resolveUrl(String path) {
        if (path.startsWith("http://") || path.startsWith("https://")) {
            return path;
        }
        if (path.startsWith("/api/") || path.startsWith("/actuator/") || path.startsWith("/test/")) {
            return baseUrl + path;
        }
        String normalized = path.startsWith("/") ? path : "/" + path;
        return baseUrl + "/api/v1" + normalized;
    }

    public record ApiResponse(int status, String body, Map<String, java.util.List<String>> headers, JsonMapper mapper) {

        public JsonNode json() {
            return (body == null || body.isBlank()) ? mapper.createObjectNode() : mapper.readTree(body);
        }

        public <T> T as(Class<T> type) {
            return mapper.readValue(body, type);
        }

        public String code() {
            if (body == null || body.isBlank()) {
                return null;
            }
            try {
                JsonNode node = mapper.readTree(body);
                JsonNode codeNode = node.get("code");
                return (codeNode != null && !codeNode.isNull()) ? codeNode.asString() : null;
            } catch (Exception ignored) {
                return null;
            }
        }

        public String summary() {
            String errorCode = code();
            return errorCode == null ? String.valueOf(status) : status + " " + errorCode;
        }

        public String header(String name) {
            for (Map.Entry<String, java.util.List<String>> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name) && !entry.getValue().isEmpty()) {
                    return entry.getValue().getFirst();
                }
            }
            return null;
        }
    }
}
