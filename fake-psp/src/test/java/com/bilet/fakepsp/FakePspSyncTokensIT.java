package com.bilet.fakepsp;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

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
class FakePspSyncTokensIT {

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
    void tok_ok_captures_immediately_and_sends_valid_signed_webhook() {
        String ref = UUID.randomUUID().toString();
        var res = client.createPayment(ref, 20_000, "tok_ok");

        assertThat(res.status()).isEqualTo(200);
        assertThat(res.json().path("status").asString()).isEqualTo("CAPTURED");
        assertThat(res.json().path("merchantReference").asString()).isEqualTo(ref);
        assertThat(res.json().path("amountMinor").asLong()).isEqualTo(20_000);
        assertThat(res.json().path("paymentId").asString()).isNotBlank();
        assertThat(res.json().path("declineCode").isNull()).isTrue();

        var get = client.getPayment(ref);
        assertThat(get.status()).isEqualTo(200);
        assertThat(get.json().path("status").asString()).isEqualTo("CAPTURED");

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            var hooks = receiver.forReference(ref);
            assertThat(hooks).hasSize(1);
            var h = hooks.getFirst();
            assertThat(h.type()).isEqualTo("payment.captured");
            assertThat(h.paymentId()).isEqualTo(res.json().path("paymentId").asString());
            assertThat(h.amountMinor()).isEqualTo(20_000);
            assertThat(h.occurredAt()).isEqualTo("2027-01-01T12:00:00Z");
            assertThat(WebhookReceiver.verifyHmac(SECRET, h.rawBody(), h.signatureHeader())).isTrue();
            assertThat(WebhookReceiver.parseTimestamp(h.signatureHeader()))
                    .isEqualTo(Instant.parse("2027-01-01T12:00:00Z").getEpochSecond());
        });
    }

    @Test
    void tok_declined_returns_declined_with_insufficient_funds() {
        String ref = UUID.randomUUID().toString();
        var res = client.createPayment(ref, 15_000, "tok_declined");

        assertThat(res.status()).isEqualTo(200);
        assertThat(res.json().path("status").asString()).isEqualTo("DECLINED");
        assertThat(res.json().path("declineCode").asString()).isEqualTo("insufficient_funds");

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            var hooks = receiver.forReference(ref);
            assertThat(hooks).hasSize(1);
            assertThat(hooks.getFirst().type()).isEqualTo("payment.declined");
            assertThat(WebhookReceiver.verifyHmac(SECRET, hooks.getFirst().rawBody(), hooks.getFirst().signatureHeader()))
                    .isTrue();
        });
    }

    @Test
    void tok_no_webhook_captures_without_sending_webhook() {
        String ref = UUID.randomUUID().toString();
        var res = client.createPayment(ref, 9_000, "tok_no_webhook");

        assertThat(res.status()).isEqualTo(200);
        assertThat(res.json().path("status").asString()).isEqualTo("CAPTURED");
        await().during(Duration.ofMillis(200)).atMost(Duration.ofSeconds(3))
                .untilAsserted(() -> assertThat(receiver.forReference(ref)).isEmpty());
    }

    @Test
    void tok_dup_webhook_sends_duplicate_event_id_and_distinct_event_id() {
        String ref = UUID.randomUUID().toString();
        var res = client.createPayment(ref, 22_000, "tok_dup_webhook");
        assertThat(res.status()).isEqualTo(200);
        assertThat(res.json().path("status").asString()).isEqualTo("CAPTURED");

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            var hooks = receiver.forReference(ref);
            assertThat(hooks).hasSize(3);
            assertThat(hooks.get(0).eventId()).isEqualTo(hooks.get(1).eventId());
            assertThat(hooks.get(0).rawBody()).isEqualTo(hooks.get(1).rawBody());
            assertThat(hooks.get(2).eventId()).isNotEqualTo(hooks.get(0).eventId());
            assertThat(hooks).allSatisfy(h -> {
                assertThat(h.type()).isEqualTo("payment.captured");
                assertThat(WebhookReceiver.verifyHmac(SECRET, h.rawBody(), h.signatureHeader())).isTrue();
            });
        });
    }

    @Test
    void tok_out_of_order_sends_captured_then_pending_webhook() {
        String ref = UUID.randomUUID().toString();
        var res = client.createPayment(ref, 14_000, "tok_out_of_order");
        assertThat(res.status()).isEqualTo(200);
        assertThat(res.json().path("status").asString()).isEqualTo("CAPTURED");

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            var hooks = receiver.forReference(ref);
            assertThat(hooks).hasSize(2);
            assertThat(hooks.get(0).type()).isEqualTo("payment.captured");
            assertThat(hooks.get(1).type()).isEqualTo("payment.pending");
            assertThat(hooks.get(0).eventId()).isNotEqualTo(hooks.get(1).eventId());
        });
    }

    @Test
    void tok_wrong_amount_captures_100_minor_less() {
        String ref = UUID.randomUUID().toString();
        var res = client.createPayment(ref, 20_000, "tok_wrong_amount");

        assertThat(res.status()).isEqualTo(200);
        assertThat(res.json().path("status").asString()).isEqualTo("CAPTURED");
        assertThat(res.json().path("amountMinor").asLong()).isEqualTo(19_900);

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            var hooks = receiver.forReference(ref);
            assertThat(hooks).hasSize(1);
            assertThat(hooks.getFirst().amountMinor()).isEqualTo(19_900);
        });
    }
}
