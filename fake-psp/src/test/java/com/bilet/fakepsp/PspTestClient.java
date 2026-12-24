package com.bilet.fakepsp;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class PspTestClient {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final RestClient restClient;

    PspTestClient(int port) {
        this.restClient = RestClient.builder()
                .baseUrl("http://127.0.0.1:" + port)
                .build();
    }

    HttpResult createPayment(String merchantReference, long amountMinor, String cardToken) {
        return createPayment(merchantReference, amountMinor, "TRY", cardToken);
    }

    HttpResult createPayment(String merchantReference, long amountMinor, String currency, String cardToken) {
        Map<String, Object> body = Map.of(
                "merchantReference", merchantReference,
                "amountMinor", amountMinor,
                "currency", currency,
                "cardToken", cardToken);
        return restClient.post()
                .uri("/psp/v1/payments")
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", merchantReference)
                .body(body)
                .exchange((req, res) -> toResult(res.getStatusCode().value(), res.getBody().readAllBytes()));
    }

    HttpResult getPayment(String merchantReference) {
        return restClient.get()
                .uri("/psp/v1/payments/by-reference/{ref}", merchantReference)
                .exchange((req, res) -> toResult(res.getStatusCode().value(), res.getBody().readAllBytes()));
    }

    HttpResult cancelPayment(String merchantReference) {
        return restClient.post()
                .uri("/psp/v1/payments/by-reference/{ref}/cancel", merchantReference)
                .exchange((req, res) -> toResult(res.getStatusCode().value(), res.getBody().readAllBytes()));
    }

    HttpResult refund(String idempotencyKey, String merchantReference, long amountMinor) {
        var spec = restClient.post()
                .uri("/psp/v1/refunds")
                .contentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null) {
            spec = spec.header("Idempotency-Key", idempotencyKey);
        }
        return spec.body(Map.of("merchantReference", merchantReference, "amountMinor", amountMinor))
                .exchange((req, res) -> toResult(res.getStatusCode().value(), res.getBody().readAllBytes()));
    }

    HttpResult balance() {
        return restClient.get()
                .uri("/psp/v1/test/balance")
                .exchange((req, res) -> toResult(res.getStatusCode().value(), res.getBody().readAllBytes()));
    }

    HttpResult liveness() {
        return restClient.get()
                .uri("/actuator/health/liveness")
                .exchange((req, res) -> toResult(res.getStatusCode().value(), res.getBody().readAllBytes()));
    }

    private static HttpResult toResult(int status, byte[] bytes) {
        String raw = new String(bytes, StandardCharsets.UTF_8);
        JsonNode json = raw.isBlank() ? JSON.missingNode() : JSON.readTree(raw);
        return new HttpResult(status, raw, json);
    }

    record HttpResult(int status, String rawBody, JsonNode json) {}
}
