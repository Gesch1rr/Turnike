package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient;
import com.bilet.support.TestFixtures.OrderFixture;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("http")
class PaymentConcurrencyHttpIT extends PaymentIntegrationTest {

    @Test
    void PAY_22_psp_cevap_vermezken_51_istek() throws Exception {
        var event = testData.createEvent(
                "Büyük Konser", "Salon",
                clock.instant().plus(Duration.ofDays(30)),
                clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(29)),
                6, "PUBLISHED", 60);
        var users = testData.users(51);
        List<OrderFixture> orders = new ArrayList<>(51);
        for (int i = 0; i < 51; i++) {
            var hold = testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1)));
            orders.add(testData.pendingOrder(hold));
        }

        psp.hang();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<ApiClient.ApiResponse>> futures = new ArrayList<>(50);
            for (int i = 0; i < 50; i++) {
                OrderFixture order = orders.get(i);
                int idx = i;
                futures.add(CompletableFuture.supplyAsync(
                        () -> postPayment(order.userId(), order.id(), "hang-key-" + idx, "tok_ok"), pool));
            }

            Awaitility.await()
                    .atMost(Duration.ofSeconds(10))
                    .pollInterval(Duration.ofMillis(25))
                    .until(() -> psp.inFlight() == 50);

            OrderFixture order51 = orders.get(50);
            long startNanos = System.nanoTime();
            var rejected = postPayment(order51.userId(), order51.id(), "hang-key-50", "tok_ok");
            long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();

            assertThat(rejected.summary()).isEqualTo("503 PAYMENT_UNAVAILABLE");
            assertThat(rejected.header("Retry-After")).isNotBlank();
            assertThat(elapsedMs).isLessThan(500L);
            assertThat(totalAttemptCount()).isEqualTo(50);

            List<ApiClient.ApiResponse> responses = futures.stream().map(CompletableFuture::join).toList();
            assertThat(responses).allSatisfy(r -> assertThat(r.status()).isEqualTo(202));

            psp.capture();
            var retried = postPayment(order51.userId(), order51.id(), "hang-key-50", "tok_ok");
            assertThat(retried.status()).isEqualTo(201);
            assertThat(totalAttemptCount()).isEqualTo(51);
        } finally {
            psp.releaseHang();
        }
    }
}
