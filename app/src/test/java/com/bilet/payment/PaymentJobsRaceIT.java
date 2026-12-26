package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.order.api.RefundReason;
import com.bilet.support.RaceRunner;
import com.bilet.support.TestFixtures.AttemptFixture;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("yaris")
class PaymentJobsRaceIT extends PaymentIntegrationTest {

    @Test
    void GEN_03b_saati_kayik_iki_sunucu_odeme_ile_sure_isi() throws Exception {
        int tours = 150 * raceScale();
        var event = testData.standardEvent();
        var u1 = testData.u1();
        Instant t0 = clock.instant();
        int paymentWins = 0;
        int deadlineWins = 0;

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                resetOrderAndPaymentTables();
                clock.set(t0);
            }
            var order = testData.pendingOrder(testData.activeHold(event, u1, List.of(event.seatId(1), event.seatId(2))));
            Instant deadline = order.paymentDeadline();
            clock.set(deadline);
            psp.reset();
            psp.pending();
            long paymentDelayNanos = ThreadLocalRandom.current().nextLong(0, 3_000_000L);
            long jobDelayNanos = ThreadLocalRandom.current().nextLong(0, 8_000_000L);
            int tour = t;

            Map<String, Integer> counts = RaceRunner.race(2, i -> {
                if (i == 0) {
                    LockSupport.parkNanos(paymentDelayNanos);
                    return api.asUser(u1.id())
                            .withDrift(Duration.ofSeconds(-3))
                            .withHeader("Idempotency-Key", "drift-key-" + tour)
                            .post("/orders/" + order.id() + "/payments", payBody("tok_async_ok"))
                            .summary();
                }
                LockSupport.parkNanos(jobDelayNanos);
                jobs.run("PaymentDeadlineJob", deadline.plusSeconds(3));
                return "JOB";
            });

            assertThat(counts.keySet()).as("tour=%d counts=%s", t, counts)
                    .noneMatch(k -> k.startsWith("!!") || k.startsWith("5"));
            String st = orderStatus(order.id());
            int openAttempts = jdbc.sql(
                            "SELECT count(*) FROM payment_attempt WHERE order_id = :id AND status IN ('INITIATED', 'PENDING')")
                    .param("id", order.id()).query(Integer.class).single();

            if ("PENDING_PAYMENT".equals(st)) {
                paymentWins++;
                assertThat(counts).containsKey("202");
                assertThat(openAttempts).isEqualTo(1);
            } else {
                deadlineWins++;
                assertThat(st).isEqualTo("EXPIRED");
                assertThat(counts).containsKey("409 ORDER_CLOSED");
                assertThat(openAttempts).isZero();
                int avail = jdbc.sql("SELECT count(*) FROM event_seat WHERE id IN (:s1, :s2) AND status = 'AVAILABLE'")
                        .param("s1", event.seatId(1)).param("s2", event.seatId(2)).query(Integer.class).single();
                assertThat(avail).isEqualTo(2);
            }
        }
        assertThat(paymentWins).isGreaterThan(0);
        assertThat(deadlineWins).isGreaterThan(0);
    }

    @Test
    void GEN_11a_ayni_is_iki_instanceta_ayni_anda() throws Exception {
        var event = testData.createEvent(
                "Çoklu İş", "Salon",
                clock.instant().plus(Duration.ofDays(30)),
                clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(29)),
                6, "PUBLISHED", 220);
        var users = testData.users(200);
        Instant t0 = clock.instant();

        List<AttemptFixture> attempts = new ArrayList<>(100);
        for (int i = 0; i < 100; i++) {
            var order = testData.pendingOrder(testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1))));
            var attempt = testData.orderWithOpenAttempt(order);
            psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());
            attempts.add(attempt);
        }

        List<UUID> refundAttemptIds = new ArrayList<>(100);
        for (int i = 100; i < 200; i++) {
            var paid = testData.paidOrder(testData.pendingOrder(
                    testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1)))));
            markOrderRefundPendingSql(paid, RefundReason.USER_CANCELLED, t0, false);
            insertRefundSql(paid.attemptId(), paid.orderId(), RefundReason.USER_CANCELLED, paid.order().totalMinor(), t0);
            refundAttemptIds.add(paid.attemptId());
        }

        Instant reconcileTime = t0.plusSeconds(10);
        Map<String, Integer> recRes = RaceRunner.race(2, i -> {
            jobs.run("PaymentReconcileJob", reconcileTime);
            return "OK";
        });
        assertThat(recRes).containsEntry("OK", 2);
        for (AttemptFixture a : attempts) {
            assertThat(psp.calls("status", a.id().toString())).isEqualTo(1);
            assertThat(orderStatus(a.orderId())).isEqualTo("PAID");
        }

        Map<String, Integer> refRes = RaceRunner.race(2, i -> {
            jobs.run("RefundJob", t0);
            return "OK";
        });
        assertThat(refRes).containsEntry("OK", 2);
        for (UUID aid : refundAttemptIds) {
            assertThat(psp.calls("refunds", aid.toString())).isEqualTo(1);
        }
        int refundedOrders = jdbc.sql("SELECT count(*) FROM orders WHERE status = 'REFUNDED'").query(Integer.class).single();
        assertThat(refundedOrders).isEqualTo(100);
    }

    @Test
    void GEN_11b_sure_isi_iki_instanceta_ayni_anda() throws Exception {
        var event = testData.createEvent(
                "Süre Yarışı", "Salon",
                clock.instant().plus(Duration.ofDays(30)),
                clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(29)),
                6, "PUBLISHED", 60);
        var users = testData.users(50);
        Instant now = clock.instant();
        Instant pastDeadline = now.minusSeconds(40);

        for (int i = 0; i < 50; i++) {
            var order = testData.pendingOrder(testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1))));
            jdbc.sql("UPDATE orders SET payment_deadline = :d WHERE id = :id")
                    .param("d", ts(pastDeadline)).param("id", order.id()).update();
            if (i < 10) {
                var attempt = testData.orderWithOpenAttempt(order);
                psp.seedPending(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());
            }
        }

        Map<String, Integer> res = RaceRunner.race(2, i -> {
            jobs.run("PaymentDeadlineJob", now);
            return "OK";
        });

        assertThat(res).containsEntry("OK", 2);
        int expired = jdbc.sql("SELECT count(*) FROM orders WHERE status = 'EXPIRED'").query(Integer.class).single();
        int closedEvents = jdbc.sql("SELECT count(*) FROM outbox_event WHERE type = 'order.closed'").query(Integer.class).single();
        int available = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :e AND status = 'AVAILABLE'")
                .param("e", event.id()).query(Integer.class).single();
        assertThat(expired).isEqualTo(50);
        assertThat(closedEvents).isEqualTo(50);
        assertThat(available).isEqualTo(60);
    }

}
