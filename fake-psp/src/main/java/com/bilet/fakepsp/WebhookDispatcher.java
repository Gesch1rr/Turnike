package com.bilet.fakepsp;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;

@Component
class WebhookDispatcher {

    private static final Logger LOG = LoggerFactory.getLogger(WebhookDispatcher.class);

    private final RestClient restClient;
    private final FakePspProperties properties;
    private final Clock clock;
    private final JsonMapper jsonMapper;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    WebhookDispatcher(RestClient restClient, FakePspProperties properties, Clock clock, JsonMapper jsonMapper) {
        this.restClient = restClient;
        this.properties = properties;
        this.clock = clock;
        this.jsonMapper = jsonMapper;
    }

    void sendAsync(String type, PaymentRecord record) {
        String rawBody = serialize(type, record, newEventId(), clock.instant());
        executor.submit(() -> deliverWithRetries(rawBody, record.merchantReference(), type));
    }

    void sendDelayedAsync(String type, PaymentRecord record, Duration delay) {
        executor.submit(() -> {
            if (!sleep(delay)) {
                return;
            }
            String rawBody = serialize(type, record, newEventId(), clock.instant());
            deliverWithRetries(rawBody, record.merchantReference(), type);
        });
    }

    void sendDuplicateCapturedAsync(PaymentRecord record) {
        Instant now = clock.instant();
        String firstBody = serialize("payment.captured", record, newEventId(), now);
        String distinctBody = serialize("payment.captured", record, newEventId(), now);
        executor.submit(() -> {
            deliverWithRetries(firstBody, record.merchantReference(), "payment.captured");
            deliverWithRetries(firstBody, record.merchantReference(), "payment.captured");
            deliverWithRetries(distinctBody, record.merchantReference(), "payment.captured");
        });
    }

    void sendOutOfOrderAsync(PaymentRecord record) {
        Instant now = clock.instant();
        String capturedBody = serialize("payment.captured", record, newEventId(), now);
        String pendingBody = serialize("payment.pending", record, newEventId(), now);
        executor.submit(() -> {
            deliverWithRetries(capturedBody, record.merchantReference(), "payment.captured");
            deliverWithRetries(pendingBody, record.merchantReference(), "payment.pending");
        });
    }

    private void deliverWithRetries(String rawBody, String merchantReference, String type) {
        List<Duration> retryDelays = properties.webhookRetryDelays();
        for (int attempt = 0; attempt <= retryDelays.size(); attempt++) {
            if (attempt > 0 && !sleep(retryDelays.get(attempt - 1))) {
                return;
            }
            if (sendOnce(rawBody)) {
                return;
            }
        }
        LOG.warn("Webhook delivery exhausted for reference={} type={}", merchantReference, type);
    }

    private boolean sendOnce(String rawBody) {
        long epochSeconds = clock.instant().getEpochSecond();
        String signature = WebhookSigner.signHeader(epochSeconds, rawBody, properties.webhookSecret());
        try {
            Boolean ok = restClient.post()
                    .uri(properties.webhookUrl())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Psp-Signature", signature)
                    .body(rawBody)
                    .exchange((request, response) -> response.getStatusCode().is2xxSuccessful());
            return Boolean.TRUE.equals(ok);
        } catch (RestClientException ex) {
            return false;
        }
    }

    private String serialize(String type, PaymentRecord record, String eventId, Instant occurredAt) {
        WebhookPayload payload = new WebhookPayload(
                eventId,
                type,
                record.merchantReference(),
                record.paymentId(),
                record.amountMinor(),
                occurredAt);
        return jsonMapper.writeValueAsString(payload);
    }

    private static String newEventId() {
        return "evt_" + UUID.randomUUID();
    }

    private static boolean sleep(Duration delay) {
        if (!delay.isPositive()) {
            return true;
        }
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
