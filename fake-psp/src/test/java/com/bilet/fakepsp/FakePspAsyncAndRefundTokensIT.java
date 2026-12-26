package com.bilet.fakepsp;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestClockConfig.class)
class FakePspAsyncAndRefundTokensIT {

    private static final String SECRET = "test-webhook-secret-at-least-32-bytes";
    private static WebhookReceiver receiver;

    @LocalServerPort
    private int port;

    @Autowired
    private TestClockConfig.MutableClock clock;

    private PspTestClient client;

    @BeforeAll
    static void startReceiver() throws IOException {
        receiver = new WebhookReceiver();
    }

    @AfterAll
    static void stopReceiver() {
        receiver.close();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("fake-psp.webhook-url", () -> receiver.url());
        registry.add("fake-psp.webhook-secret", () -> SECRET);
        registry.add("fake-psp.delays.async-ok", () -> "100ms");
        registry.add("fake-psp.delays.timeout-ok", () -> "200ms");
        registry.add("fake-psp.delays.timeout-lost", () -> "150ms");
        registry.add("fake-psp.delays.late-ok", () -> "250ms");
        registry.add("fake-psp.webhook-retry-delays", () -> "20ms,20ms");
    }

    @BeforeEach
    void setUp() {
        client = new PspTestClient(port);
        receiver.reset();
        clock.set(Instant.parse("2027-01-01T12:00:00Z"));
    }

    @Test
    void tok_async_ok_starts_pending_and_captures_after_delay() {
        String ref = UUID.randomUUID().toString();
        var res = client.createPayment(ref, 12_000, "tok_async_ok");

        assertThat(res.status()).isEqualTo(200);
        assertThat(res.json().path("status").asString()).isEqualTo("PENDING");

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            assertThat(client.getPayment(ref).json().path("status").asString()).isEqualTo("CAPTURED");
            var hooks = receiver.forReference(ref);
            assertThat(hooks).hasSize(1);
            assertThat(hooks.getFirst().type()).isEqualTo("payment.captured");
        });
    }

    @Test
    void tok_async_ok_cancelled_before_delay_does_not_capture() {
        String ref = UUID.randomUUID().toString();
        assertThat(client.createPayment(ref, 12_000, "tok_async_ok").json().path("status").asString())
                .isEqualTo("PENDING");

        var cancelled = client.cancelPayment(ref);
        assertThat(cancelled.status()).isEqualTo(200);
        assertThat(cancelled.json().path("status").asString()).isEqualTo("CANCELLED");

        await().during(Duration.ofMillis(250)).atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            assertThat(client.getPayment(ref).json().path("status").asString()).isEqualTo("CANCELLED");
            assertThat(receiver.forReference(ref))
                    .noneMatch(h -> "payment.captured".equals(h.type()));
        });
    }

    @Test
    void tok_timeout_ok_captures_immediately_while_delaying_response_and_webhook() throws Exception {
        String ref = UUID.randomUUID().toString();
        assertThat(client.getPayment(ref).status()).isEqualTo(404);

        long startNanos = System.nanoTime();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var future = pool.submit(() -> client.createPayment(ref, 18_000, "tok_timeout_ok"));
            var firstSeen = await().atMost(Duration.ofSeconds(1))
                    .until(() -> client.getPayment(ref), get -> get.status() == 200);
            assertThat(firstSeen.json().path("status").asString()).isEqualTo("CAPTURED");
            var res = future.get();
            long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
            assertThat(res.status()).isEqualTo(200);
            assertThat(res.json().path("status").asString()).isEqualTo("CAPTURED");
            assertThat(elapsedMs).isGreaterThanOrEqualTo(150);
        }
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            var hooks = receiver.forReference(ref);
            assertThat(hooks).hasSize(1);
            assertThat(hooks.getFirst().type()).isEqualTo("payment.captured");
            assertThat(Duration.ofNanos(hooks.getFirst().receivedNanos() - startNanos))
                    .isGreaterThanOrEqualTo(Duration.ofMillis(200));
        });
    }

    @Test
    void tok_timeout_lost_delays_response_and_leaves_no_record() {
        String ref = UUID.randomUUID().toString();
        long startNanos = System.nanoTime();
        var res = client.createPayment(ref, 18_000, "tok_timeout_lost");
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();

        assertThat(elapsedMs).isGreaterThanOrEqualTo(120);
        assertThat(res.status()).isGreaterThanOrEqualTo(500);
        assertThat(client.getPayment(ref).status()).isEqualTo(404);
        assertThat(receiver.forReference(ref)).isEmpty();
    }

    @Test
    void tok_late_ok_rejects_cancel_with_503_then_captures_after_delay() {
        String ref = UUID.randomUUID().toString();
        var res = client.createPayment(ref, 25_000, "tok_late_ok");
        assertThat(res.status()).isEqualTo(200);
        assertThat(res.json().path("status").asString()).isEqualTo("PENDING");

        assertThat(client.cancelPayment(ref).status()).isEqualTo(503);

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            assertThat(client.getPayment(ref).json().path("status").asString()).isEqualTo("CAPTURED");
            var hooks = receiver.forReference(ref);
            assertThat(hooks).hasSize(1);
            assertThat(hooks.getFirst().type()).isEqualTo("payment.captured");
        });
        assertThat(client.cancelPayment(ref).json().path("status").asString()).isEqualTo("CAPTURED");
    }

    @Test
    void tok_refund_flaky_fails_three_times_then_succeeds_idempotently() {
        String ref = UUID.randomUUID().toString();
        assertThat(client.createPayment(ref, 20_000, "tok_refund_flaky").status()).isEqualTo(200);

        String refundKey = UUID.randomUUID().toString();
        assertThat(client.refund(refundKey, ref, 20_000).status()).isEqualTo(500);
        assertThat(client.refund(refundKey, ref, 20_000).status()).isEqualTo(500);
        assertThat(client.refund(refundKey, ref, 20_000).status()).isEqualTo(500);

        var ok = client.refund(refundKey, ref, 20_000);
        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.json().path("status").asString()).isEqualTo("SUCCEEDED");
        String refundId = ok.json().path("refundId").asString();
        assertThat(refundId).isNotBlank();

        var again = client.refund(refundKey, ref, 20_000);
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.json().path("refundId").asString()).isEqualTo(refundId);
    }

    @Test
    void tok_refund_dead_always_fails_with_500() {
        String ref = UUID.randomUUID().toString();
        assertThat(client.createPayment(ref, 20_000, "tok_refund_dead").status()).isEqualTo(200);

        String refundKey = UUID.randomUUID().toString();
        for (int i = 0; i < 6; i++) {
            assertThat(client.refund(refundKey, ref, 20_000).status()).isEqualTo(500);
        }
    }

    @Test
    void unknown_token_returns_400_and_never_logs_card_token() {
        Logger logger = (Logger) LoggerFactory.getLogger("com.bilet.fakepsp");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            String secretToken = "tok_secret_never_log_9999";
            var res = client.createPayment(UUID.randomUUID().toString(), 10_000, secretToken);
            assertThat(res.status()).isEqualTo(400);
            assertThat(res.rawBody()).doesNotContain(secretToken);
            assertThat(appender.list)
                    .noneMatch(e -> e.getFormattedMessage().contains(secretToken));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void unknown_reference_returns_404_and_health_liveness_is_up() {
        assertThat(client.getPayment(UUID.randomUUID().toString()).status()).isEqualTo(404);
        assertThat(client.refund(null, UUID.randomUUID().toString(), 10_000).status()).isEqualTo(400);
        var health = client.liveness();
        assertThat(health.status()).isEqualTo(200);
        assertThat(health.json().path("status").asString()).isEqualTo("UP");
    }
}
