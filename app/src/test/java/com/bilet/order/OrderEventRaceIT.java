package com.bilet.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.messaging.api.QueueNames;
import com.bilet.order.api.ConfirmResult;
import com.bilet.order.api.RefundReason;
import com.bilet.support.RaceRunner;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.LockSupport;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("yaris")
class OrderEventRaceIT extends OrderTestSupport {

    @Test
    void CAT_06a_etkinlik_iptali_ile_odeme_onayi_ayni_anda() throws Exception {
        var admin = testData.admin("admin-cat6a@test.local");
        var u1 = testData.u1();
        int tours = 150 * raceScale();
        int cancelledCount = 0;
        int refundedCount = 0;

        for (int t = 0; t < tours; t++) {
            var event = testData.standardEvent();
            var attempt = testData.orderWithOpenAttempt(
                    testData.pendingOrder(testData.activeHold(event, u1, List.of(event.seatId(1), event.seatId(2)))));
            Instant now = clock.instant();
            long confirmDelay = ThreadLocalRandom.current().nextLong(0, 12_000_000L);
            var adminClient = api.asAdmin(admin.id());

            Map<String, Integer> counts = RaceRunner.race(2, i -> {
                if (i == 0) {
                    LockSupport.parkNanos(confirmDelay);
                    ConfirmResult res = captureAndConfirm(attempt.orderId(), attempt.id(), attempt.amountMinor(), now);
                    return res instanceof ConfirmResult.Confirmed ? "CONFIRMED" : "REJECTED_" + ((ConfirmResult.Rejected) res).reason();
                }
                var resp = adminClient.post("/admin/events/" + event.id() + "/cancel", null);
                jobs.run("OutboxPublisher", now);
                return resp.summary();
            });

            assertThat(counts.keySet()).noneMatch(k -> k.startsWith("!!"));
            jobs.run("OutboxPublisher", now);

            Awaitility.await()
                    .atMost(Duration.ofSeconds(3))
                    .pollInterval(Duration.ofMillis(10))
                    .untilAsserted(() -> assertThat(orderStatus(attempt.orderId()))
                            .isIn("CANCELLED", "REFUND_PENDING"));

            String status = orderStatus(attempt.orderId());
            if ("CANCELLED".equals(status)) {
                cancelledCount++;
                assertThat(orderCloseReason(attempt.orderId())).isEqualTo("EVENT_CANCELLED");
                assertThat(refundCount(attempt.orderId(), "EVENT_CANCELLED")).isEqualTo(1);
            } else {
                refundedCount++;
                txTemplate.executeWithoutResult(s -> {
                    insertRefundSql(attempt.id(), attempt.orderId(), RefundReason.EVENT_CANCELLED, attempt.amountMinor(), now);
                    jdbc.sql("UPDATE refund SET status = 'SUCCEEDED' WHERE attempt_id = :id").param("id", attempt.id()).update();
                    orderPaymentApi.markRefunded(attempt.orderId(), attempt.id(), now);
                });
                assertThat(orderStatus(attempt.orderId())).isEqualTo("REFUNDED");
                assertThat(refundCount(attempt.orderId(), "EVENT_CANCELLED")).isEqualTo(1);
            }
            assertThat(seatStatus(event.seatId(1))).isEqualTo("AVAILABLE");
            assertThat(seatStatus(event.seatId(2))).isEqualTo("AVAILABLE");
            assertThat(ticketCount(attempt.orderId(), "VALID")).isZero();
        }
        messages.awaitIdle(List.of(QueueNames.ORDER_EVENT_CANCELLED));
        assertThat(cancelledCount).isGreaterThan(0);
        assertThat(refundedCount).isGreaterThan(0);
    }

    @Test
    void INV_11_surenin_bittigi_anda_post_orders_ile_yeni_rezervasyon() throws Exception {
        var event = testData.standardEvent();
        var u1 = testData.u1();
        var u2 = testData.u2();
        Instant t0 = clock.instant();
        int tours = 100 * raceScale();
        int orderWins = 0;
        int holdWins = 0;

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                jdbc.sql("DELETE FROM order_item").update();
                jdbc.sql("DELETE FROM orders").update();
                jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL, hold_expires_at = NULL WHERE event_id = :id")
                        .param("id", event.id()).update();
                jdbc.sql("DELETE FROM seat_hold WHERE event_id = :id").param("id", event.id()).update();
                clock.set(t0);
            }
            var hold = testData.activeHold(event, u1, List.of(event.seatId(1), event.seatId(2)));
            clock.set(hold.expiresAt());
            var u1Client = api.asUser(u1.id()).withDrift(Duration.ofMillis(-500));
            var u2Client = api.asUser(u2.id()).withDrift(Duration.ofMillis(500));
            long delay = ThreadLocalRandom.current().nextLong(0, 6_000_000L);

            Map<String, Integer> counts = RaceRunner.race(2, i -> {
                if (i == 0) {
                    LockSupport.parkNanos(delay);
                    return "ORD:" + u1Client.post("/orders", createOrderBody(hold.id())).summary();
                }
                return "HLD:" + u2Client.post("/events/" + event.id() + "/holds", Map.of("seatIds", List.of(event.seatId(1)))).summary();
            });

            if (counts.containsKey("ORD:201")) {
                orderWins++;
                assertThat(counts).containsKey("HLD:409 SEAT_UNAVAILABLE");
            } else {
                holdWins++;
                assertThat(counts).containsKey("ORD:409 HOLD_EXPIRED");
                assertThat(counts).containsKey("HLD:201");
            }
        }
        assertThat(orderWins).isGreaterThan(0);
        assertThat(holdWins).isGreaterThan(0);
    }

    @Test
    void INV_23_etkinlik_iptali_ile_rezervasyon_ayni_anda() throws Exception {
        var admin = testData.admin("admin-inv23@test.local");
        var users = testData.users(10);
        int tours = 40 * raceScale();

        for (int t = 0; t < tours; t++) {
            var event = testData.standardEvent();
            Instant t0 = clock.instant();
            List<Map.Entry<UUID, UUID>> createdHolds = new CopyOnWriteArrayList<>();

            Map<String, Integer> counts = RaceRunner.race(11, i -> {
                if (i == 10) {
                    return "CANCEL:" + api.asAdmin(admin.id()).post("/admin/events/" + event.id() + "/cancel", null).summary();
                }
                var u = users.get(i);
                var r = api.asUser(u.id()).post("/events/" + event.id() + "/holds", Map.of("seatIds", List.of(event.seatId(i + 1))));
                if (r.status() == 201) {
                    createdHolds.add(Map.entry(u.id(), UUID.fromString(r.json().get("holdId").asString())));
                }
                return "HOLD:" + r.summary();
            });

            assertThat(counts.keySet()).noneMatch(k -> k.startsWith("!!"));
            assertThat(counts.get("CANCEL:200")).isEqualTo(1);
            int hold201 = counts.getOrDefault("HOLD:201", 0);
            int hold409 = counts.getOrDefault("HOLD:409 EVENT_NOT_ON_SALE", 0);
            assertThat(hold201 + hold409).isEqualTo(10);

            var afterCancel = api.asUser(users.getFirst().id())
                    .post("/events/" + event.id() + "/holds", Map.of("seatIds", List.of(event.seatId(12))));
            assertThat(afterCancel.summary()).isEqualTo("409 EVENT_NOT_ON_SALE");

            for (var entry : createdHolds) {
                var orderResp = api.asUser(entry.getKey()).post("/orders", createOrderBody(entry.getValue()));
                assertThat(orderResp.summary()).isEqualTo("409 EVENT_NOT_ON_SALE");
            }
            assertThat(jdbc.sql("SELECT count(*) FROM orders WHERE event_id = :id")
                    .param("id", event.id()).query(Integer.class).single()).isZero();

            Instant afterTtl = t0.plus(Duration.ofMinutes(10));
            clock.set(afterTtl);
            jobs.run("HoldExpiryJob", afterTtl);

            assertThat(jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id AND status = 'AVAILABLE'")
                    .param("id", event.id()).query(Integer.class).single()).isEqualTo(12);
        }
        messages.drain();
    }
}
