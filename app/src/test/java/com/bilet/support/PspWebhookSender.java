package com.bilet.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.json.JsonMapper;

final class PspWebhookSender {

    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final JsonMapper mapper;

    PspWebhookSender(JsonMapper mapper) {
        this.mapper = mapper;
    }

    ApiClient.ApiResponse send(
            String webhookUrl,
            String webhookSecret,
            String eventId,
            String type,
            String merchantReference,
            String paymentId,
            long amountMinor,
            Map<String, Object> extraFields,
            Instant timestamp) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", eventId);
        body.put("type", type);
        body.put("merchantReference", merchantReference);
        body.put("paymentId", paymentId);
        body.put("amountMinor", amountMinor);
        body.put("occurredAt", timestamp.toString());
        body.putAll(extraFields);
        return sendRaw(webhookUrl, webhookSecret, mapper.writeValueAsString(body), timestamp);
    }

    ApiClient.ApiResponse sendRaw(String webhookUrl, String webhookSecret, String rawBody, Instant timestamp) {
        if (webhookUrl == null) {
            throw new IllegalStateException("Webhook URL is not configured");
        }
        String signature = sign(rawBody, timestamp.getEpochSecond(), webhookSecret);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(webhookUrl))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("Psp-Signature", signature)
                .POST(HttpRequest.BodyPublishers.ofString(rawBody, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new ApiClient.ApiResponse(resp.statusCode(), resp.body(), resp.headers().map(), mapper);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Webhook call interrupted", e);
        }
    }

    static String sign(String rawBody, long epochSeconds, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal((epochSeconds + "." + rawBody).getBytes(StandardCharsets.UTF_8));
            return "t=" + epochSeconds + ",v1=" + HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to sign webhook", e);
        }
    }
}
