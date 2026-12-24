package com.bilet.fakepsp;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestClockConfig.class)
class FakePspConcurrencyAndIdempotencyIT {

    private static final String SECRET = "test-webhook-secret-at-least-32-bytes";
    private static WebhookReceiver receiver;

    @LocalServerPort
    private int port;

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
        registry.add("fake-psp.delays.async-ok", () -> "60ms");
        registry.add("fake-psp.delays.timeout-ok", () -> "250ms");
        registry.add("fake-psp.delays.timeout-lost", () -> "100ms");
        registry.add("fake-psp.delays.late-ok", () -> "500ms");
        registry.add("fake-psp.webhook-retry-delays", () -> "20ms,20ms");
    }

    @BeforeEach
    void setUp() {
        client = new PspTestClient(port);
        receiver.reset();
    }

    @Test
    void PAY_05b_cancel_tombstone_blocks_subsequent_payment_without_webhook() {
        long capturedBefore = client.balance().json().path("capturedMinor").asLong();
        String ref = UUID.randomUUID().toString();

        var cancel = client.cancelPayment(ref);
        assertThat(cancel.status()).isEqualTo(200);
        assertThat(cancel.json().path("status").asString()).isEqualTo("CANCELLED");

        var latePay = client.createPayment(ref, 20_000, "tok_ok");
        assertThat(latePay.status()).isEqualTo(200);
        assertThat(latePay.json().path("status").asString()).isEqualTo("CANCELLED");
        assertThat(latePay.json().path("paymentId").asString())
                .isEqualTo(cancel.json().path("paymentId").asString());

        await().during(Duration.ofMillis(150)).atMost(Duration.ofSeconds(3))
                .untilAsserted(() -> assertThat(receiver.forReference(ref)).isEmpty());

        assertThat(client.balance().json().path("capturedMinor").asLong()).isEqualTo(capturedBefore);
    }

    @Test
    void idempotent_payment_under_concurrency_returns_single_payment_and_balance() throws Exception {
        long capturedBefore = client.balance().json().path("capturedMinor").asLong();
        String ref = UUID.randomUUID().toString();
        var results = runConcurrently(20, () -> client.createPayment(ref, 17_500, "tok_ok"));

        Set<String> paymentIds = new HashSet<>();
        for (var r : results) {
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.json().path("status").asString()).isEqualTo("CAPTURED");
            paymentIds.add(r.json().path("paymentId").asString());
        }
        assertThat(paymentIds).hasSize(1);

        await().atMost(Duration.ofSeconds(3))
                .untilAsserted(() -> assertThat(receiver.forReference(ref)).hasSize(1));
        assertThat(client.balance().json().path("capturedMinor").asLong())
                .isEqualTo(capturedBefore + 17_500);
    }

    @Test
    void idempotent_refund_under_concurrency_counts_once() throws Exception {
        String ref = UUID.randomUUID().toString();
        assertThat(client.createPayment(ref, 30_000, "tok_no_webhook").status()).isEqualTo(200);
        long refundedBefore = client.balance().json().path("refundedMinor").asLong();

        String refundKey = UUID.randomUUID().toString();
        var results = runConcurrently(20, () -> client.refund(refundKey, ref, 30_000));

        Set<String> refundIds = new HashSet<>();
        for (var r : results) {
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.json().path("status").asString()).isEqualTo("SUCCEEDED");
            refundIds.add(r.json().path("refundId").asString());
        }
        assertThat(refundIds).hasSize(1);
        assertThat(client.balance().json().path("refundedMinor").asLong())
                .isEqualTo(refundedBefore + 30_000);
    }

    @Test
    void concurrent_payment_and_cancel_race_produces_single_result() throws Exception {
        int capturedWins = 0;
        int cancelledWins = 0;

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 40; i++) {
                long capturedBefore = client.balance().json().path("capturedMinor").asLong();
                String ref = UUID.randomUUID().toString();
                var ready = new CountDownLatch(2);
                var go = new CountDownLatch(1);
                boolean delayPay = (i % 2 == 0);
                var payFuture = pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    if (delayPay) {
                        Thread.sleep(1);
                    }
                    return client.createPayment(ref, 10_000, "tok_no_webhook");
                });
                var cancelFuture = pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    if (!delayPay) {
                        Thread.sleep(1);
                    }
                    return client.cancelPayment(ref);
                });
                ready.await();
                go.countDown();

                var pay = payFuture.get();
                var cancel = cancelFuture.get();
                assertThat(pay.status()).isEqualTo(200);
                assertThat(cancel.status()).isEqualTo(200);
                String status = pay.json().path("status").asString();
                assertThat(cancel.json().path("status").asString()).isEqualTo(status);
                assertThat(pay.json().path("paymentId").asString())
                        .isEqualTo(cancel.json().path("paymentId").asString());

                long capturedAfter = client.balance().json().path("capturedMinor").asLong();
                if ("CAPTURED".equals(status)) {
                    capturedWins++;
                    assertThat(capturedAfter).isEqualTo(capturedBefore + 10_000);
                } else {
                    assertThat(status).isEqualTo("CANCELLED");
                    cancelledWins++;
                    assertThat(capturedAfter).isEqualTo(capturedBefore);
                }
            }
        }

        assertThat(capturedWins).isPositive();
        assertThat(cancelledWins).isPositive();
    }

    @Test
    void balance_totals_track_captures_and_refunds_accurately() {
        var before = client.balance().json();
        long capturedBefore = before.path("capturedMinor").asLong();
        long refundedBefore = before.path("refundedMinor").asLong();

        String refOk = UUID.randomUUID().toString();
        String refWrong = UUID.randomUUID().toString();
        String refDead = UUID.randomUUID().toString();
        String refDeclined = UUID.randomUUID().toString();

        client.createPayment(refOk, 20_000, "tok_no_webhook");
        client.createPayment(refWrong, 20_000, "tok_wrong_amount");
        client.createPayment(refDead, 15_000, "tok_refund_dead");
        client.createPayment(refDeclined, 10_000, "tok_declined");

        assertThat(client.refund(UUID.randomUUID().toString(), refWrong, 19_900).status()).isEqualTo(200);
        assertThat(client.refund(UUID.randomUUID().toString(), refDead, 15_000).status()).isEqualTo(500);

        var after = client.balance().json();
        assertThat(after.path("capturedMinor").asLong())
                .isEqualTo(capturedBefore + 20_000 + 19_900 + 15_000);
        assertThat(after.path("refundedMinor").asLong())
                .isEqualTo(refundedBefore + 19_900);
    }

    @Test
    void delayed_responses_execute_concurrently_on_virtual_threads() throws Exception {
        long startNanos = System.nanoTime();
        var results = runConcurrently(30, () ->
                client.createPayment(UUID.randomUUID().toString(), 1_000, "tok_timeout_ok"));
        for (var r : results) {
            assertThat(r.status()).isEqualTo(200);
        }
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
        assertThat(elapsedMs).isLessThan(2_000);
    }

    private List<PspTestClient.HttpResult> runConcurrently(
            int threads, java.util.concurrent.Callable<PspTestClient.HttpResult> task) throws Exception {
        var ready = new CountDownLatch(threads);
        var go = new CountDownLatch(1);
        List<Future<PspTestClient.HttpResult>> futures = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return task.call();
                }));
            }
            ready.await();
            go.countDown();
            List<PspTestClient.HttpResult> results = new ArrayList<>(threads);
            for (var f : futures) {
                results.add(f.get());
            }
            return results;
        }
    }
}
