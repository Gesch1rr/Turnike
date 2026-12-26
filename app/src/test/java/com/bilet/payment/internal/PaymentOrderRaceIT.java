package com.bilet.payment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.order.api.OrderPaymentApi;
import com.bilet.order.api.OrderRefundRequested;
import com.bilet.order.api.RefundReason;
import com.bilet.payment.PaymentIntegrationTest;
import com.bilet.support.RaceDelay;
import com.bilet.support.RaceRunner;
import com.bilet.support.TestFixtures.PaidOrderFixture;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("yaris")
class PaymentOrderRaceIT extends PaymentIntegrationTest {

    @Autowired
    private OrderPaymentApi orderPaymentApi;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private PaymentResultApplier resultApplier;

    @Autowired
    private PaymentListeners listeners;

    @Test
    void ORD_14_sure_dolmasi_ile_onay_ayni_anda() throws Exception {
        int tours = 50 * raceScale();
        var event = testData.standardEvent();
        var u1 = testData.u1();
        Instant t0 = clock.instant();
        int paidWins = 0;
        int expiredWins = 0;

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                resetOrderAndPaymentTables();
                clock.set(t0);
            }
            var order = testData.pendingOrder(testData.activeHold(event, u1, List.of(event.seatId(1), event.seatId(2))));
            var attempt = testData.orderWithOpenAttempt(order);
            Instant runAt = t0.plus(Duration.ofMinutes(13));
            clock.set(runAt);
            psp.reset();
            psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());
            RaceDelay delay = RaceDelay.alternating(t, Duration.ofMillis(2));
            boolean[] expireResult = new boolean[1];

            Map<String, Integer> counts = RaceRunner.race(2, i -> {
                if (i == 0) {
                    delay.beforeFirst();
                    resultApplier.applyResult(new PspPaymentResult(attempt.id(), PaymentAttemptStatus.CAPTURED,
                            attempt.amountMinor(), "psp_" + attempt.id(), null), runAt);
                    return "APPLY";
                }
                delay.beforeSecond();
                Boolean expired = transactionTemplate.execute(s -> {
                    orderPaymentApi.lock(order.id());
                    return orderPaymentApi.expire(order.id(), runAt);
                });
                expireResult[0] = Boolean.TRUE.equals(expired);
                return expireResult[0] ? "EXPIRED" : "NOOP";
            });

            assertThat(counts.keySet()).as("tour=%d counts=%s", t, counts).noneMatch(k -> k.startsWith("!!"));
            String st = orderStatus(order.id());
            if ("PAID".equals(st)) {
                paidWins++;
                assertThat(expireResult[0]).isFalse();
                assertThat(validTicketCount(order.id())).isEqualTo(2);
                assertThat(refundCount()).isZero();
            } else {
                expiredWins++;
                assertThat(st).isEqualTo("EXPIRED");
                assertThat(expireResult[0]).isTrue();
                assertThat(validTicketCount(order.id())).isZero();
                var refund = singleRefundForOrder(order.id());
                assertThat(refund.reason()).isEqualTo("LATE_PAYMENT");
                int avail = jdbc.sql("SELECT count(*) FROM event_seat WHERE id IN (:s1, :s2) AND status = 'AVAILABLE'")
                        .param("s1", event.seatId(1)).param("s2", event.seatId(2)).query(Integer.class).single();
                assertThat(avail).isEqualTo(2);
            }
        }
        assertThat(paidWins).isGreaterThan(0);
        assertThat(expiredWins).isGreaterThan(0);
    }

    @Test
    void PAY_29_iade_tuketicisi_ile_gec_webhook_ayni_anda() throws Exception {
        int runs = 3 * raceScale();
        var event = testData.createEvent(
                "Deadlock Testi", "Salon",
                clock.instant().plus(Duration.ofDays(30)),
                clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(29)),
                6, "PUBLISHED", 50);
        var users = testData.users(40);
        long seed = 20261225L;

        for (int run = 0; run < runs; run++) {
            if (run > 0) {
                resetOrderAndPaymentTables();
            }
            Instant now = clock.instant();
            List<PaidOrderFixture> orders = new ArrayList<>(40);
            for (int i = 0; i < 40; i++) {
                var paid = testData.paidOrder(testData.pendingOrder(
                        testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1)))));
                markOrderRefundPendingSql(paid, RefundReason.USER_CANCELLED, now, false);
                orders.add(paid);
            }

            long deadlocksBefore = databaseDeadlocks();
            sqlCounter.reset();

            List<Runnable> tasks = new ArrayList<>(80);
            for (PaidOrderFixture paid : orders) {
                var msg = new OrderRefundRequested(paid.orderId(), paid.attemptId(),
                        paid.order().totalMinor(), RefundReason.USER_CANCELLED);
                tasks.add(() -> listeners.processRefundRequested(msg, now));
                tasks.add(() -> {
                    for (int k = 0; k < 5; k++) {
                        resultApplier.applyResult(new PspPaymentResult(paid.attemptId(), PaymentAttemptStatus.CAPTURED,
                                paid.order().totalMinor(), paid.pspPaymentId(), null), now);
                    }
                });
            }
            Collections.shuffle(tasks, new Random(seed + run));

            CountDownLatch start = new CountDownLatch(1);
            try (var pool = Executors.newFixedThreadPool(40)) {
                List<Future<?>> futures = new ArrayList<>(80);
                for (Runnable task : tasks) {
                    futures.add(pool.submit(() -> {
                        start.await();
                        task.run();
                        return null;
                    }));
                }
                start.countDown();
                for (Future<?> f : futures) {
                    f.get();
                }
            }

            long deadlocksAfter = databaseDeadlocks();
            assertThat(deadlocksAfter - deadlocksBefore)
                    .as("run=%d seed=%d deadlocks", run, seed + run).isZero();
            assertThat(sqlCounter.sqlStateCount("40P01"))
                    .as("run=%d seed=%d 40P01", run, seed + run).isZero();
            assertThat(sqlCounter.sqlStateCount("55P03"))
                    .as("run=%d seed=%d 55P03", run, seed + run).isZero();
            assertThat(refundCount()).isEqualTo(40);
        }
    }

    private long databaseDeadlocks() {
        Long count = jdbc.sql("SELECT deadlocks FROM pg_stat_database WHERE datname = current_database()")
                .query(Long.class).single();
        return count != null ? count : 0L;
    }
}
