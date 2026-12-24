package com.bilet.fakepsp;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
class FakePspWebhookRetryIT {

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
        registry.add("fake-psp.delays.async-ok", () -> "50ms");
        registry.add("fake-psp.delays.timeout-ok", () -> "50ms");
        registry.add("fake-psp.delays.timeout-lost", () -> "50ms");
        registry.add("fake-psp.delays.late-ok", () -> "50ms");
        registry.add("fake-psp.webhook-retry-delays", () -> "10ms,10ms,10ms,10ms,10ms");
    }

    @BeforeEach
    void setUp() {
        client = new PspTestClient(port);
        receiver.reset();
        clock.set(Instant.parse("2027-01-01T12:00:00Z"));
    }

    @Test
    void PAY_32_webhook_retries_six_times_re_signing_with_advancing_clock() {
        List<Duration> normalIntervals = List.of(
                Duration.ofSeconds(1),
                Duration.ofSeconds(5),
                Duration.ofSeconds(30),
                Duration.ofMinutes(2),
                Duration.ofMinutes(10));
        AtomicInteger attemptCounter = new AtomicInteger();

        receiver.onWebhook(event -> {
            int attempt = attemptCounter.incrementAndGet();
            if (attempt <= 5) {
                clock.advance(normalIntervals.get(attempt - 1));
                return 503;
            }
            return 200;
        });

        String ref = UUID.randomUUID().toString();
        var res = client.createPayment(ref, 20_000, "tok_ok");
        assertThat(res.status()).isEqualTo(200);

        await().atMost(Duration.ofSeconds(3))
                .untilAsserted(() -> assertThat(receiver.forReference(ref)).hasSize(6));

        await().during(Duration.ofMillis(100)).atMost(Duration.ofSeconds(3))
                .untilAsserted(() -> assertThat(receiver.forReference(ref)).hasSize(6));

        var attempts = receiver.forReference(ref);
        String firstBody = attempts.getFirst().rawBody();
        String firstEventId = attempts.getFirst().eventId();
        long firstT = WebhookReceiver.parseTimestamp(attempts.getFirst().signatureHeader());

        List<Long> expectedOffsets = List.of(0L, 1L, 6L, 36L, 156L, 756L);
        for (int i = 0; i < 6; i++) {
            var attempt = attempts.get(i);
            assertThat(attempt.rawBody()).isEqualTo(firstBody);
            assertThat(attempt.eventId()).isEqualTo(firstEventId);
            long t = WebhookReceiver.parseTimestamp(attempt.signatureHeader());
            assertThat(t - firstT).isEqualTo(expectedOffsets.get(i));
            assertThat(WebhookReceiver.verifyHmac(SECRET, attempt.rawBody(), attempt.signatureHeader())).isTrue();
        }

        long sixthT = WebhookReceiver.parseTimestamp(attempts.get(5).signatureHeader());
        assertThat(sixthT - firstT).isEqualTo(756L);

        long nowEpoch = clock.instant().getEpochSecond();
        assertThat(Math.abs(nowEpoch - sixthT)).isLessThanOrEqualTo(300L);
        assertThat(Math.abs(nowEpoch - firstT)).isGreaterThan(300L);
    }

    @Test
    void webhook_stops_after_max_retries_when_receiver_keeps_failing() {
        receiver.onWebhook(event -> 500);

        String ref = UUID.randomUUID().toString();
        assertThat(client.createPayment(ref, 10_000, "tok_ok").status()).isEqualTo(200);

        await().atMost(Duration.ofSeconds(3))
                .untilAsserted(() -> assertThat(receiver.forReference(ref)).hasSize(6));

        await().during(Duration.ofMillis(100)).atMost(Duration.ofSeconds(3))
                .untilAsserted(() -> assertThat(receiver.forReference(ref)).hasSize(6));
    }
}
