package com.bilet.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.common.api.ErrorCode;
import com.bilet.order.api.ConfirmResult;
import com.bilet.support.RaceRunner;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("yaris")
class OrderRaceIT extends OrderTestSupport {

    @Test
    void ORD_01_ayni_rezervasyondan_8_eszamanli_siparis() throws Exception {
        var event = testData.standardEvent();
        var u1 = testData.u1();
        int tours = 40 * raceScale();

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                resetOrderTables(event.id());
            }
            var hold = testData.activeHold(event, u1, List.of(event.seatId(1), event.seatId(2)));
            var client = api.asUser(u1.id());
            Set<String> orderIds = ConcurrentHashMap.newKeySet();
            Set<Instant> deadlines = ConcurrentHashMap.newKeySet();

            Map<String, Integer> counts = RaceRunner.race(8, i -> {
                var r = client.post("/orders", createOrderBody(hold.id()));
                if (r.status() == 200 || r.status() == 201) {
                    orderIds.add(r.json().get("orderId").asString());
                    deadlines.add(Instant.parse(r.json().get("paymentDeadline").asString()));
                }
                return r.summary();
            });

            assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of("201", 1, "200", 7));
            assertThat(orderIds).hasSize(1);
            assertThat(deadlines).hasSize(1);
            assertThat(jdbc.sql("SELECT count(*) FROM orders").query(Integer.class).single()).isEqualTo(1);
            assertThat(jdbc.sql("SELECT count(*) FROM order_item").query(Integer.class).single()).isEqualTo(2);
        }
    }

    @Test
    void ORD_07a_iptal_ile_odeme_onayi_ayni_anda() throws Exception {
        var event = testData.standardEvent();
        var u1 = testData.u1();
        int tours = 150 * raceScale();
        int cancelWins = 0;
        int confirmWins = 0;

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                resetOrderTables(event.id());
            }
            var attempt = testData.orderWithOpenAttempt(
                    testData.pendingOrder(testData.activeHold(event, u1, List.of(event.seatId(1), event.seatId(2)))));
            var client = api.asUser(u1.id());
            Instant now = clock.instant();
            long confirmDelay = ThreadLocalRandom.current().nextLong(0, 12_000_000L);
            String[] cancelStateChangedStatus = new String[1];

            Map<String, Integer> counts = RaceRunner.race(2, i -> {
                if (i == 0) {
                    LockSupport.parkNanos(confirmDelay);
                    ConfirmResult res = captureAndConfirm(attempt.orderId(), attempt.id(), attempt.amountMinor(), now);
                    return res instanceof ConfirmResult.Confirmed ? "CONFIRMED" : "REJECTED_" + ((ConfirmResult.Rejected) res).reason();
                }
                var r = client.post("/orders/" + attempt.orderId() + "/cancel", cancelBody("PENDING_PAYMENT"));
                if ("ORDER_STATE_CHANGED".equals(r.code())) {
                    cancelStateChangedStatus[0] = r.json().get("orderStatus").asString();
                }
                return r.summary();
            });

            assertThat(counts.keySet()).noneMatch(k -> k.startsWith("!!"));
            if (counts.containsKey("200")) {
                cancelWins++;
                assertThat(orderStatus(attempt.orderId())).isEqualTo("CANCELLED");
                assertThat(counts).containsKey("REJECTED_LATE_PAYMENT");
                assertThat(refundCount(attempt.orderId(), "LATE_PAYMENT")).isEqualTo(1);
                assertThat(ticketCount(attempt.orderId(), "VALID")).isZero();
            } else {
                confirmWins++;
                assertThat(counts).containsKey("409 ORDER_STATE_CHANGED");
                assertThat(counts).containsKey("CONFIRMED");
                assertThat(cancelStateChangedStatus[0]).isEqualTo("PAID");
                assertThat(orderStatus(attempt.orderId())).isEqualTo("PAID");
                assertThat(ticketCount(attempt.orderId(), "VALID")).isEqualTo(2);
                assertThat(jdbc.sql("SELECT count(*) FROM refund WHERE order_id = :id")
                        .param("id", attempt.orderId()).query(Integer.class).single()).isZero();
            }
        }
        assertThat(cancelWins).isGreaterThan(0);
        assertThat(confirmWins).isGreaterThan(0);
    }

    @Test
    void ORD_09a_odenmis_siparis_ayni_anda_iptal_edilir() throws Exception {
        var event = testData.standardEvent();
        var u1 = testData.u1();
        int tours = 40 * raceScale();

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                resetOrderTables(event.id());
            }
            var paid = testData.paidOrder(
                    testData.pendingOrder(testData.activeHold(event, u1, List.of(event.seatId(1), event.seatId(2)))));
            var client = api.asUser(u1.id());

            Map<String, Integer> counts = RaceRunner.race(4, i -> {
                var r = client.post("/orders/" + paid.orderId() + "/cancel", cancelBody("PAID"));
                if (r.status() == 200) {
                    assertThat(r.json().get("status").asString()).isEqualTo("REFUND_PENDING");
                }
                return r.summary();
            });

            assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of("200", 4));
            assertThat(orderStatus(paid.orderId())).isEqualTo("REFUND_PENDING");
            assertThat(outboxCount("order.refund-requested", paid.orderId())).isEqualTo(1);
            Long refundAmount = jdbc.sql("""
                    SELECT (payload->>'amountMinor')::bigint
                    FROM outbox_event
                    WHERE type = 'order.refund-requested' AND aggregate_id = :id
                    """)
                    .param("id", paid.orderId())
                    .query(Long.class)
                    .single();
            assertThat(refundAmount).isEqualTo(20_000L);
            assertThat(ticketCount(paid.orderId(), "VOID")).isEqualTo(2);
            assertThat(seatStatus(event.seatId(1))).isEqualTo("AVAILABLE");
            assertThat(seatStatus(event.seatId(2))).isEqualTo("AVAILABLE");
        }
    }

    @Test
    void ORD_14_sure_dolmasi_ile_onay_ayni_anda() throws Exception {
        var event = testData.standardEvent();
        var u1 = testData.u1();
        Instant t0 = clock.instant();
        int tours = 50 * raceScale();
        int paidWins = 0;
        int expiredWins = 0;

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                resetOrderTables(event.id());
                clock.set(t0);
            }
            var attempt = testData.orderWithOpenAttempt(
                    testData.pendingOrder(testData.activeHold(event, u1, List.of(event.seatId(1), event.seatId(2)))));
            Instant afterDeadline = t0.plus(Duration.ofMinutes(13));
            clock.set(afterDeadline);
            long confirmDelay = (t % 2 == 0) ? 0L : ThreadLocalRandom.current().nextLong(0, 3_000_000L);
            long expireDelay = (t % 2 == 0) ? ThreadLocalRandom.current().nextLong(0, 3_000_000L) : 0L;

            Map<String, Integer> counts = RaceRunner.race(2, i -> {
                if (i == 0) {
                    if (confirmDelay > 0L) {
                        LockSupport.parkNanos(confirmDelay);
                    }
                    ConfirmResult res = captureAndConfirm(attempt.orderId(), attempt.id(), attempt.amountMinor(), afterDeadline);
                    return res instanceof ConfirmResult.Confirmed ? "CONFIRMED" : "REJECTED_" + ((ConfirmResult.Rejected) res).reason();
                }
                if (expireDelay > 0L) {
                    LockSupport.parkNanos(expireDelay);
                }
                boolean expired = retryingTransaction.run(ErrorCode.BUSY,
                        () -> orderPaymentApi.expire(attempt.orderId(), afterDeadline));
                return expired ? "EXPIRED_TRUE" : "EXPIRED_FALSE";
            });

            assertThat(counts.keySet()).noneMatch(k -> k.startsWith("!!"));
            String finalStatus = orderStatus(attempt.orderId());
            if ("PAID".equals(finalStatus)) {
                paidWins++;
                assertThat(counts).containsKey("CONFIRMED");
                assertThat(counts).containsKey("EXPIRED_FALSE");
                assertThat(ticketCount(attempt.orderId(), "VALID")).isEqualTo(2);
                assertThat(jdbc.sql("SELECT count(*) FROM refund WHERE order_id = :id")
                        .param("id", attempt.orderId()).query(Integer.class).single()).isZero();
            } else {
                expiredWins++;
                assertThat(finalStatus).isEqualTo("EXPIRED");
                assertThat(counts).containsKey("EXPIRED_TRUE");
                assertThat(counts).containsKey("REJECTED_LATE_PAYMENT");
                assertThat(seatStatus(event.seatId(1))).isEqualTo("AVAILABLE");
                assertThat(seatStatus(event.seatId(2))).isEqualTo("AVAILABLE");
                assertThat(refundCount(attempt.orderId(), "LATE_PAYMENT")).isEqualTo(1);
            }
        }
        assertThat(paidWins).isGreaterThan(0);
        assertThat(expiredWins).isGreaterThan(0);
    }

    private void resetOrderTables(UUID eventId) {
        jdbc.sql("DELETE FROM refund").update();
        jdbc.sql("DELETE FROM ticket").update();
        jdbc.sql("DELETE FROM outbox_event").update();
        jdbc.sql("DELETE FROM order_item").update();
        jdbc.sql("UPDATE orders SET status = 'CANCELLED', paid_attempt_id = NULL").update();
        jdbc.sql("DELETE FROM payment_attempt").update();
        jdbc.sql("DELETE FROM orders").update();
        jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL, hold_expires_at = NULL WHERE event_id = :id")
                .param("id", eventId).update();
        jdbc.sql("DELETE FROM seat_hold WHERE event_id = :id").param("id", eventId).update();
    }
}
