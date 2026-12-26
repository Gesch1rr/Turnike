package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient;
import com.bilet.support.RowLock;
import com.bilet.support.TestFixtures.OrderFixture;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("db")
class PaymentPoolAndLockDbIT extends PaymentIntegrationTest {

    @Test
    void PAY_23_psp_beklerken_veritabani_baglantisi_tutulmaz() {
        var event = testData.createEvent(
                "Havuz Konseri", "Salon",
                clock.instant().plus(Duration.ofDays(30)),
                clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(29)),
                6, "PUBLISHED", 40);
        var users = testData.users(30);
        List<OrderFixture> orders = new ArrayList<>(30);
        for (int i = 0; i < 30; i++) {
            orders.add(testData.pendingOrder(testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1)))));
        }

        psp.hang();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<ApiClient.ApiResponse>> futures = new ArrayList<>(30);
            for (int i = 0; i < 30; i++) {
                OrderFixture order = orders.get(i);
                int idx = i;
                futures.add(CompletableFuture.supplyAsync(
                        () -> postPayment(order.userId(), order.id(), "pool-key-" + idx, "tok_ok"), pool));
            }

            Awaitility.await()
                    .atMost(Duration.ofSeconds(10))
                    .pollInterval(Duration.ofMillis(25))
                    .until(() -> psp.inFlight() == 30);

            int activeConnections = hikariDataSource().getHikariPoolMXBean().getActiveConnections();
            assertThat(activeConnections).isZero();

            int idleInTx = jdbc.sql(
                            "SELECT count(*) FROM pg_stat_activity "
                                    + "WHERE datname = current_database() "
                                    + "AND pid <> pg_backend_pid() "
                                    + "AND state = 'idle in transaction'")
                    .query(Integer.class).single();
            assertThat(idleInTx).isZero();

            var listResp = api.asUser(users.getFirst().id()).get("/orders");
            assertThat(listResp.status()).isEqualTo(200);

            psp.releaseHang();
            futures.forEach(CompletableFuture::join);
        } finally {
            psp.releaseHang();
        }
    }

    @Test
    void GEN_06c_tekrar_psp_cagrisini_kapsamaz() {
        var order = testData.pendingOrder();
        psp.capture();
        AtomicReference<RowLock> lockRef = new AtomicReference<>();

        psp.onPaymentRequest(ref -> {
            RowLock lock = rowLock().lock("orders", order.id());
            lockRef.set(lock);
            Thread.ofVirtual().start(() -> {
                try {
                    Thread.sleep(2_800L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    lock.rollback();
                }
            });
        });

        try {
            var resp = postPayment(order.userId(), order.id(), "retry-apply-01", "tok_ok");
            assertThat(resp.status()).isEqualTo(201);
            assertThat(resp.json().get("orderStatus").asString()).isEqualTo("PAID");
            assertThat(psp.calls("payments")).isEqualTo(1);
            assertThat(attemptCount(order.id())).isEqualTo(1);
            assertThat(sqlCounter.sqlStateCount("55P03")).isGreaterThanOrEqualTo(1);
            assertThat(metrics.delta("payment.attempt", "status", "CAPTURED")).isEqualTo(1.0);
        } finally {
            RowLock lock = lockRef.get();
            if (lock != null) {
                lock.rollback();
            }
        }
    }

    @Test
    void PAY_04a_zaman_asimi_sonrasi_okuma_siparisi_kilitleyip_tutarli_sonuc_doner() {
        var order = testData.pendingOrder();
        psp.fail500();
        AtomicReference<RowLock> lockRef = new AtomicReference<>();

        psp.onPaymentRequest(ref -> {
            RowLock lock = rowLock().lock("orders", order.id());
            lockRef.set(lock);
            Thread.ofVirtual().start(() -> {
                try {
                    lock.awaitBlocked(1, Duration.ofSeconds(2));
                    lock.execute(
                            "UPDATE payment_attempt SET status = 'CANCELLED' WHERE id = ?",
                            UUID.fromString(ref));
                    lock.execute(
                            "UPDATE orders SET status = 'EXPIRED', close_reason = 'DEADLINE' WHERE id = ?",
                            order.id());
                    lock.execute(
                            "UPDATE seat_hold SET status = 'EXPIRED' WHERE id = ?",
                            order.holdId());
                    lock.execute(
                            "UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, "
                                    + "owner_user_id = NULL, hold_expires_at = NULL WHERE hold_id = ?",
                            order.holdId());
                    lock.commit();
                } catch (RuntimeException ex) {
                    lock.rollback();
                }
            });
        });

        try {
            var resp = postPayment(order.userId(), order.id(), "timeout-lock-01", "tok_ok");
            assertThat(resp.status()).isEqualTo(201);
            assertThat(resp.json().get("status").asString()).isEqualTo("CANCELLED");
            assertThat(resp.json().get("orderStatus").asString()).isEqualTo("EXPIRED");
        } finally {
            RowLock lock = lockRef.get();
            if (lock != null) {
                lock.rollback();
            }
        }
    }
}
