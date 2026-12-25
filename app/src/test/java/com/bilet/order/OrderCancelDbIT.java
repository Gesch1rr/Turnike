package com.bilet.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.order.api.ConfirmResult;
import com.bilet.order.api.RefundReason;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("db")
class OrderCancelDbIT extends OrderTestSupport {

    @Test
    void ORD_06_odeme_beklerken_iptal_koltuklari_birakir_ve_gec_tahsilati_reddeder() {
        var attempt = testData.orderWithOpenAttempt();
        var u2 = testData.u2();

        var cancelResp = api.asUser(attempt.userId())
                .post("/orders/" + attempt.orderId() + "/cancel", cancelBody("PENDING_PAYMENT"));
        assertThat(cancelResp.status()).isEqualTo(200);
        assertThat(cancelResp.json().get("status").asString()).isEqualTo("CANCELLED");
        assertThat(orderCloseReason(attempt.orderId())).isEqualTo("USER_CANCELLED");
        assertThat(outboxCount("order.closed", attempt.orderId())).isEqualTo(1);

        var u2Hold = api.asUser(u2.id())
                .post("/events/" + attempt.eventId() + "/holds", Map.of("seatIds", List.of(attempt.order().hold().seatIds().getFirst())));
        assertThat(u2Hold.status()).isEqualTo(201);

        ConfirmResult lateResult = captureAndConfirm(attempt.orderId(), attempt.id(), attempt.amountMinor(), clock.instant());
        assertThat(lateResult).isEqualTo(new ConfirmResult.Rejected(RefundReason.LATE_PAYMENT));
        assertThat(orderStatus(attempt.orderId())).isEqualTo("CANCELLED");
        assertThat(refundCount(attempt.orderId(), "LATE_PAYMENT")).isEqualTo(1);
    }

    @Test
    void ORD_07b_expectedStatus_gercek_durumla_uyusmaz() {
        var event = testData.standardEvent();
        var u1 = testData.u1();
        var u2 = testData.u2();
        var paid = testData.paidOrder(testData.pendingOrder(testData.activeHold(event, u1, List.of(event.seatId(1)))));
        var pending = testData.pendingOrder(testData.activeHold(event, u2, List.of(event.seatId(2))));
        int initialOutbox = jdbc.sql("SELECT count(*) FROM outbox_event").query(Integer.class).single();

        var r1 = api.asUser(u1.id()).post("/orders/" + paid.orderId() + "/cancel", cancelBody("PENDING_PAYMENT"));
        assertThat(r1.summary()).isEqualTo("409 ORDER_STATE_CHANGED");
        assertThat(r1.json().get("orderStatus").asString()).isEqualTo("PAID");

        var r2 = api.asUser(u2.id()).post("/orders/" + pending.id() + "/cancel", cancelBody("PAID"));
        assertThat(r2.summary()).isEqualTo("409 ORDER_STATE_CHANGED");
        assertThat(r2.json().get("orderStatus").asString()).isEqualTo("PENDING_PAYMENT");

        var r3 = api.asUser(u2.id()).post("/orders/" + pending.id() + "/cancel", cancelBody("EXPIRED"));
        assertThat(r3.summary()).isEqualTo("400 VALIDATION_FAILED");

        assertThat(orderStatus(paid.orderId())).isEqualTo("PAID");
        assertThat(orderStatus(pending.id())).isEqualTo("PENDING_PAYMENT");
        assertThat(ticketCount(paid.orderId(), "VALID")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_event").query(Integer.class).single()).isEqualTo(initialOutbox);
    }

    @Test
    void ORD_08b_iade_penceresi_uctan() {
        var event = testData.standardEvent();
        var u1 = testData.u1();
        var u2 = testData.u2();
        var p1 = testData.paidOrder(testData.pendingOrder(testData.activeHold(event, u1, List.of(event.seatId(1)))));
        var p2 = testData.paidOrder(testData.pendingOrder(testData.activeHold(event, u2, List.of(event.seatId(2)))));
        Instant cutoff = event.startsAt().minus(Duration.ofHours(24));

        clock.set(cutoff.minusMillis(1));
        var r1 = api.asUser(u1.id()).post("/orders/" + p1.orderId() + "/cancel", cancelBody("PAID"));
        assertThat(r1.status()).isEqualTo(200);
        assertThat(r1.json().get("status").asString()).isEqualTo("REFUND_PENDING");

        clock.set(cutoff);
        var r2 = api.asUser(u2.id()).post("/orders/" + p2.orderId() + "/cancel", cancelBody("PAID"));
        assertThat(r2.summary()).isEqualTo("409 REFUND_WINDOW_CLOSED");
        assertThat(orderStatus(p2.orderId())).isEqualTo("PAID");
        assertThat(ticketCount(p2.orderId(), "VALID")).isEqualTo(1);
        assertThat(seatStatus(event.seatId(2))).isEqualTo("SOLD");
    }

    @Test
    void ORD_09b_ayni_iptal_istegi_sonradan_tekrar_gelir() {
        var event = testData.standardEvent();
        var u1 = testData.u1();
        var u2 = testData.u2();
        var oRefunded = testData.paidOrder(testData.pendingOrder(testData.activeHold(event, u1, List.of(event.seatId(1)))));
        assertThat(api.asUser(u1.id()).post("/orders/" + oRefunded.orderId() + "/cancel", cancelBody("PAID")).status()).isEqualTo(200);
        txTemplate.executeWithoutResult(s -> {
            insertRefundSql(oRefunded.attemptId(), oRefunded.orderId(), RefundReason.USER_CANCELLED, oRefunded.order().totalMinor(), clock.instant());
            jdbc.sql("UPDATE refund SET status = 'SUCCEEDED' WHERE attempt_id = :id").param("id", oRefunded.attemptId()).update();
            orderPaymentApi.markRefunded(oRefunded.orderId(), oRefunded.attemptId(), clock.instant());
        });

        var oCancelled = testData.pendingOrder(testData.activeHold(event, u2, List.of(event.seatId(2))));
        assertThat(api.asUser(u2.id()).post("/orders/" + oCancelled.id() + "/cancel", cancelBody("PENDING_PAYMENT")).status()).isEqualTo(200);

        int outboxBefore = jdbc.sql("SELECT count(*) FROM outbox_event").query(Integer.class).single();

        var r1 = api.asUser(u1.id()).post("/orders/" + oRefunded.orderId() + "/cancel", cancelBody("PAID"));
        assertThat(r1.status()).isEqualTo(200);
        assertThat(r1.json().get("status").asString()).isEqualTo("REFUNDED");

        var r2 = api.asUser(u2.id()).post("/orders/" + oCancelled.id() + "/cancel", cancelBody("PENDING_PAYMENT"));
        assertThat(r2.status()).isEqualTo(200);
        assertThat(r2.json().get("status").asString()).isEqualTo("CANCELLED");

        assertThat(jdbc.sql("SELECT count(*) FROM outbox_event").query(Integer.class).single()).isEqualTo(outboxBefore);
    }

    @Test
    void ORD_10_iptal_edilen_koltuk_yeniden_satilir() {
        var event = testData.standardEvent();
        var u1 = testData.u1();
        var u2 = testData.u2();
        long seat1 = event.seatId(1);
        var u1Paid = testData.paidOrder(testData.pendingOrder(testData.activeHold(event, u1, List.of(seat1))));

        assertThat(api.asUser(u1.id()).post("/orders/" + u1Paid.orderId() + "/cancel", cancelBody("PAID")).status())
                .isEqualTo(200);

        var u2HoldResp = api.asUser(u2.id()).post("/events/" + event.id() + "/holds", Map.of("seatIds", List.of(seat1)));
        assertThat(u2HoldResp.status()).isEqualTo(201);
        UUID u2HoldId = UUID.fromString(u2HoldResp.json().get("holdId").asString());

        var u2OrderResp = api.asUser(u2.id()).post("/orders", createOrderBody(u2HoldId));
        assertThat(u2OrderResp.status()).isEqualTo(201);
        UUID u2OrderId = UUID.fromString(u2OrderResp.json().get("orderId").asString());

        UUID u2AttemptId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO payment_attempt (id, order_id, client_key, request_hash, status, amount_minor, check_count, next_check_at, needs_review, created_at, updated_at)
                VALUES (:id, :orderId, 'u2-key-0001', 'hash', 'INITIATED', 10000, 0, :now, false, :now, :now)
                """)
                .param("id", u2AttemptId)
                .param("orderId", u2OrderId)
                .param("now", ts(clock.instant()))
                .update();

        ConfirmResult confirmed = captureAndConfirm(u2OrderId, u2AttemptId, 10_000L, clock.instant());
        assertThat(confirmed).isEqualTo(new ConfirmResult.Confirmed());

        txTemplate.executeWithoutResult(s -> {
            insertRefundSql(u1Paid.attemptId(), u1Paid.orderId(), RefundReason.USER_CANCELLED, 10_000L, clock.instant());
            jdbc.sql("UPDATE refund SET status = 'SUCCEEDED' WHERE attempt_id = :id").param("id", u1Paid.attemptId()).update();
            orderPaymentApi.markRefunded(u1Paid.orderId(), u1Paid.attemptId(), clock.instant());
        });

        assertThat(ticketCount(u1Paid.orderId(), "VOID")).isEqualTo(1);
        assertThat(ticketCount(u2OrderId, "VALID")).isEqualTo(1);
        assertThat(orderStatus(u1Paid.orderId())).isEqualTo("REFUNDED");
        assertThat(orderStatus(u2OrderId)).isEqualTo("PAID");
    }
}
