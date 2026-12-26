package com.bilet.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("db")
class ScriptedPspIT extends IntegrationTest {

    @Test
    void bekleyen_istek_varken_reset_sayaci_eksiye_dusurmez() throws Exception {
        psp.hang();
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        int count = 20;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<Void>> futures = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String body = jsonMapper.writeValueAsString(Map.of(
                        "merchantReference", UUID.randomUUID().toString(),
                        "amountMinor", 10_000,
                        "currency", "TRY",
                        "cardToken", "tok_ok"));
                HttpRequest req = HttpRequest.newBuilder(URI.create(psp.baseUrl() + "/psp/v1/payments"))
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(5))
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build();
                futures.add(CompletableFuture.runAsync(() -> {
                    try {
                        http.send(req, HttpResponse.BodyHandlers.discarding());
                    } catch (Exception ignored) {
                    }
                }, pool));
            }

            Awaitility.await()
                    .atMost(Duration.ofSeconds(5))
                    .pollInterval(Duration.ofMillis(10))
                    .until(() -> psp.inFlight() == count);

            psp.reset();
            futures.forEach(CompletableFuture::join);
        }

        assertThat(psp.inFlight()).isZero();
    }
}
