package com.bilet.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.catalog.api.EventCancelled;
import com.bilet.messaging.api.QueueNames;
import com.bilet.order.api.ConfirmResult;
import com.bilet.order.api.RefundReason;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("db")
class OrderEventCancelDbIT extends OrderTestSupport {

    @Test
    void ORD_11a_yarida_kalan_iptal_mesaji_yeniden_gelir() {
        var event = testData.createEvent(
                "Buyuk Konser", "Arena",
                clock.instant().plus(Duration.ofDays(30)),
                clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(29)),
                6, "PUBLISHED", 250);
        var users = testData.users(250);
        List<UUID> firstHundred = new ArrayList<>(100);
        Instant earlier = clock.instant().minusSeconds(60);

        for (int i = 0; i < 250; i++) {
            var hold = testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1)));
            var paid = testData.paidOrder(testData.pendingOrder(hold));
            if (i < 100) {
                firstHundred.add(paid.orderId());
                jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL WHERE hold_id = :hid")
                        .param("hid", paid.holdId()).update();
                jdbc.sql("UPDATE ticket SET status = 'VOID', voided_at = :now WHERE order_id = :oid")
                        .param("now", ts(earlier)).param("oid", paid.orderId()).update();
                jdbc.sql("UPDATE orders SET status = 'REFUND_PENDING', close_reason = 'EVENT_CANCELLED', updated_at = :now WHERE id = :oid")
                        .param("now", ts(earlier)).param("oid", paid.orderId()).update();
                jdbc.sql("""
                        INSERT INTO outbox_event (id, type, aggregate_id, payload, occurred_at, published_at, try_count, next_try_at)
                        VALUES (:id, 'order.refund-requested', :oid, CAST(:payload AS jsonb), :now, :now, 0, :now)
                        """)
                        .param("id", UUID.randomUUID())
                        .param("oid", paid.orderId())
                        .param("payload", "{\"orderId\":\"" + paid.orderId() + "\"}")
                        .param("now", ts(earlier))
                        .update();
            }
        }
        jdbc.sql("UPDATE event SET status = 'CANCELLED', cancelled_at = :now WHERE id = :id")
                .param("now", ts(clock.instant())).param("id", event.id()).update();

        messages.deliver("event.cancelled", UUID.randomUUID(), "event.cancelled", new EventCancelled(event.id()));
        messages.awaitIdle(List.of(QueueNames.ORDER_EVENT_CANCELLED));

        assertThat(jdbc.sql("SELECT count(*) FROM orders WHERE event_id = :id AND status = 'REFUND_PENDING'")
                .param("id", event.id()).query(Integer.class).single()).isEqualTo(250);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_event WHERE type = 'order.refund-requested'")
                .query(Integer.class).single()).isEqualTo(250);
        assertThat(jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id AND status = 'AVAILABLE'")
                .param("id", event.id()).query(Integer.class).single()).isEqualTo(250);
        assertThat(jdbc.sql("SELECT count(*) FROM ticket WHERE event_id = :id AND status = 'VOID'")
                .param("id", event.id()).query(Integer.class).single()).isEqualTo(250);

        for (UUID oid : firstHundred) {
            Instant updatedAt = jdbc.sql("SELECT updated_at FROM orders WHERE id = :id")
                    .param("id", oid)
                    .query((rs, rn) -> rs.getTimestamp("updated_at").toInstant())
                    .single();
            assertThat(updatedAt).isEqualTo(earlier);
        }
    }

    @Test
    void ORD_12a_etkinlik_iptalinde_odeme_bekleyen_siparis() {
        var admin = testData.admin("admin12a@test.local");
        var attempt = testData.orderWithOpenAttempt();

        assertThat(api.asAdmin(admin.id()).post("/admin/events/" + attempt.eventId() + "/cancel", null).status())
                .isEqualTo(200);
        messages.drain();

        assertThat(orderStatus(attempt.orderId())).isEqualTo("CANCELLED");
        assertThat(orderCloseReason(attempt.orderId())).isEqualTo("EVENT_CANCELLED");
        assertThat(seatStatus(attempt.order().hold().seatIds().get(0))).isEqualTo("AVAILABLE");
        assertThat(seatStatus(attempt.order().hold().seatIds().get(1))).isEqualTo("AVAILABLE");

        ConfirmResult result = captureAndConfirm(attempt.orderId(), attempt.id(), attempt.amountMinor(), clock.instant());
        assertThat(result).isEqualTo(new ConfirmResult.Rejected(RefundReason.EVENT_CANCELLED));
        assertThat(refundCount(attempt.orderId(), "EVENT_CANCELLED")).isEqualTo(1);
        assertThat(ticketCount(attempt.orderId(), "VALID")).isZero();
    }

    @Test
    void ORD_15_okutulmus_biletli_etkinlik_iptal_edilir() {
        var admin = testData.admin("admin15@test.local");
        var event = testData.standardEvent();
        var u1 = testData.user("o15-u1@test.local");
        var u2 = testData.user("o15-u2@test.local");
        var u3 = testData.user("o15-u3@test.local");

        var p1 = testData.paidOrder(testData.pendingOrder(testData.activeHold(event, u1, List.of(event.seatId(1), event.seatId(2)))));
        var p2 = testData.paidOrder(testData.pendingOrder(testData.activeHold(event, u2, List.of(event.seatId(3), event.seatId(4)))));
        var p3 = testData.paidOrder(testData.pendingOrder(testData.activeHold(event, u3, List.of(event.seatId(5), event.seatId(6)))));

        Instant checkInTime = event.startsAt().minus(Duration.ofHours(2));
        clock.set(checkInTime);
        String usedCode = p1.ticketCodes().getFirst();
        var checkIn = api.asAdmin(admin.id()).post("/admin/tickets/check-in",
                Map.of("eventId", event.id().toString(), "code", usedCode));
        assertThat(checkIn.status()).isEqualTo(200);
        Instant usedAt = Instant.parse(checkIn.json().get("usedAt").asString());

        assertThat(api.asAdmin(admin.id()).post("/admin/events/" + event.id() + "/cancel", null).status())
                .isEqualTo(200);
        messages.drain();

        assertThat(orderStatus(p1.orderId())).isEqualTo("REFUND_PENDING");
        assertThat(orderStatus(p2.orderId())).isEqualTo("REFUND_PENDING");
        assertThat(orderStatus(p3.orderId())).isEqualTo("REFUND_PENDING");
        assertThat(jdbc.sql("SELECT count(*) FROM ticket WHERE event_id = :id AND status = 'VOID'")
                .param("id", event.id()).query(Integer.class).single()).isEqualTo(6);
        Instant dbUsedAt = jdbc.sql("SELECT used_at FROM ticket WHERE code = :code")
                .param("code", usedCode)
                .query((rs, rn) -> rs.getTimestamp("used_at").toInstant())
                .single();
        assertThat(dbUsedAt).isEqualTo(usedAt);
        assertThat(outboxCount("order.refund-requested", p1.orderId())).isEqualTo(1);
        assertThat(outboxCount("order.refund-requested", p2.orderId())).isEqualTo(1);
        assertThat(outboxCount("order.refund-requested", p3.orderId())).isEqualTo(1);
        for (UUID oid : List.of(p1.orderId(), p2.orderId(), p3.orderId())) {
            String reason = jdbc.sql("""
                    SELECT payload->>'reason'
                    FROM outbox_event
                    WHERE type = 'order.refund-requested' AND aggregate_id = :id
                    """)
                    .param("id", oid)
                    .query(String.class)
                    .single();
            assertThat(reason).isEqualTo("EVENT_CANCELLED");
        }
    }

    @Test
    void CAT_06b_tahsilat_iptal_tuketicisinden_once_gelir() {
        var admin = testData.admin("admin6b@test.local");
        var attempt = testData.orderWithOpenAttempt();

        assertThat(api.asAdmin(admin.id()).post("/admin/events/" + attempt.eventId() + "/cancel", null).status())
                .isEqualTo(200);

        ConfirmResult result = captureAndConfirm(attempt.orderId(), attempt.id(), attempt.amountMinor(), clock.instant());
        assertThat(result).isEqualTo(new ConfirmResult.Rejected(RefundReason.EVENT_CANCELLED));
        assertThat(orderStatus(attempt.orderId())).isEqualTo("CANCELLED");
        assertThat(orderCloseReason(attempt.orderId())).isEqualTo("EVENT_CANCELLED");
        assertThat(refundCount(attempt.orderId(), "EVENT_CANCELLED")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM ticket WHERE order_id = :id").param("id", attempt.orderId()).query(Integer.class).single())
                .isZero();
        assertThat(outboxCount("order.paid", attempt.orderId())).isZero();

        jobs.run("OutboxPublisher", clock.instant());
        messages.awaitIdle(List.of(QueueNames.ORDER_EVENT_CANCELLED));
        assertThat(refundCount(attempt.orderId(), "EVENT_CANCELLED")).isEqualTo(1);
        assertThat(orderStatus(attempt.orderId())).isEqualTo("CANCELLED");
    }

    @Test
    void GEN_12_50_siparisten_biri_hata_verir_kalanlar_islenir() {
        var event = testData.createEvent(
                "Elli Siparis", "Salon",
                clock.instant().plus(Duration.ofDays(30)),
                clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(29)),
                6, "PUBLISHED", 50);
        var users = testData.users(50);
        List<UUID> orderIds = new ArrayList<>(50);
        for (int i = 0; i < 50; i++) {
            var paid = testData.paidOrder(testData.pendingOrder(
                    testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1)))));
            orderIds.add(paid.orderId());
        }
        orderIds.sort(java.util.Comparator.comparing(UUID::toString));
        UUID brokenOrderId = orderIds.get(16);

        jdbc.sql("UPDATE event SET status = 'CANCELLED', cancelled_at = :now WHERE id = :id")
                .param("now", ts(clock.instant())).param("id", event.id()).update();

        faults.once("orders", "BEFORE UPDATE", "OLD.id = '" + brokenOrderId + "' AND NEW.status = 'REFUND_PENDING'");

        messages.deliver("event.cancelled", UUID.randomUUID(), "event.cancelled", new EventCancelled(event.id()));
        messages.awaitIdle(List.of(QueueNames.ORDER_EVENT_CANCELLED));

        assertThat(jdbc.sql("SELECT count(*) FROM orders WHERE event_id = :id AND status = 'REFUND_PENDING'")
                .param("id", event.id()).query(Integer.class).single()).isEqualTo(50);
        assertThat(metrics.delta("job.failed", "job", "EventCancelledConsumer")).isEqualTo(1.0);
        assertThat(messages.dlqDepth(QueueNames.ORDER_EVENT_CANCELLED)).isZero();
    }

    @Test
    void published_etkinlige_gelen_iptal_mesaji_siparisleri_degistirmez() {
        var event = testData.standardEvent();
        var u1 = testData.user("pub-paid@test.local");
        var u2 = testData.user("pub-pending@test.local");
        var paid = testData.paidOrder(testData.pendingOrder(
                testData.activeHold(event, u1, List.of(event.seatId(1), event.seatId(2)))));
        var pending = testData.pendingOrder(
                testData.activeHold(event, u2, List.of(event.seatId(3), event.seatId(4))));

        messages.deliver("event.cancelled", UUID.randomUUID(), "event.cancelled", new EventCancelled(event.id()));
        messages.awaitIdle(List.of(QueueNames.ORDER_EVENT_CANCELLED));

        assertThat(orderStatus(paid.orderId())).isEqualTo("PAID");
        assertThat(orderCloseReason(paid.orderId())).isNull();
        assertThat(orderStatus(pending.id())).isEqualTo("PENDING_PAYMENT");
        assertThat(orderCloseReason(pending.id())).isNull();
        assertThat(seatStatus(event.seatId(1))).isEqualTo("SOLD");
        assertThat(seatStatus(event.seatId(2))).isEqualTo("SOLD");
        assertThat(seatStatus(event.seatId(3))).isEqualTo("HELD");
        assertThat(seatStatus(event.seatId(4))).isEqualTo("HELD");
        assertThat(ticketCount(paid.orderId(), "VALID")).isEqualTo(2);
        assertThat(ticketCount(paid.orderId(), "VOID")).isZero();
        assertThat(ticketCount(pending.id(), "VALID")).isZero();
        assertThat(jdbc.sql("SELECT status FROM seat_hold WHERE id = :id").param("id", paid.holdId()).query(String.class).single())
                .isEqualTo("CONSUMED");
        assertThat(jdbc.sql("SELECT status FROM seat_hold WHERE id = :id").param("id", pending.holdId()).query(String.class).single())
                .isEqualTo("CHECKED_OUT");
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_event WHERE type IN ('order.closed', 'order.refund-requested')")
                .query(Integer.class).single()).isZero();
        assertThat(messages.dlqDepth(QueueNames.ORDER_EVENT_CANCELLED)).isZero();
    }
}
