package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.messaging.api.QueueNames;
import com.bilet.order.api.OrderRefundRequested;
import com.bilet.order.api.RefundReason;
import com.bilet.support.TestFixtures.PaidOrderFixture;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("db")
class PaymentRefundDbIT extends PaymentIntegrationTest {

    @Test
    void PAY_24b_alti_hatadan_sonra_elle_baslatma() {
        var paid = testData.paidOrder();
        var admin = testData.admin("admin@test.local");
        Instant r = clock.instant();
        markOrderRefundPendingSql(paid, RefundReason.USER_CANCELLED, r, false);
        UUID refundId = insertRefundSql(paid.attemptId(), paid.orderId(), RefundReason.USER_CANCELLED,
                paid.order().totalMinor(), r);

        psp.refundFail500();
        List<Instant> dueTimes = List.of(
                r,
                r.plus(Duration.ofMinutes(1)),
                r.plus(Duration.ofMinutes(6)),
                r.plus(Duration.ofMinutes(21)),
                r.plus(Duration.ofMinutes(81)),
                r.plus(Duration.ofMinutes(441)));

        for (Instant t : dueTimes) {
            jobs.run("RefundJob", t.minusMillis(1));
            jobs.run("RefundJob", t);
        }

        assertThat(psp.calls("refunds", paid.attemptId().toString())).isEqualTo(6);
        var row = singleRefundForOrder(paid.orderId());
        assertThat(row.status()).isEqualTo("MANUAL_REVIEW");
        assertThat(row.tryCount()).isEqualTo(6);
        assertThat(row.lastError()).contains("500");
        assertThat(metrics.delta("refund.manual_review")).isEqualTo(1.0);

        var listed = api.asAdmin(admin.id()).get("/admin/refunds?status=MANUAL_REVIEW");
        assertThat(listed.status()).isEqualTo(200);
        assertThat(listed.json().get("items").size()).isEqualTo(1);
        assertThat(listed.json().get("items").get(0).get("refundId").asString()).isEqualTo(refundId.toString());

        psp.refundSucceed();
        clock.set(r.plus(Duration.ofMinutes(442)));
        var retry1 = api.asAdmin(admin.id()).post("/admin/refunds/" + refundId + "/retry", null);
        assertThat(retry1.status()).isEqualTo(202);
        assertThat(singleRefundForOrder(paid.orderId()).tryCount()).isZero();

        jobs.run("RefundJob", clock.instant());
        assertThat(singleRefundForOrder(paid.orderId()).status()).isEqualTo("SUCCEEDED");
        assertThat(orderStatus(paid.orderId())).isEqualTo("REFUNDED");

        var retry2 = api.asAdmin(admin.id()).post("/admin/refunds/" + refundId + "/retry", null);
        assertThat(retry2.summary()).isEqualTo("409 REFUND_NOT_RETRYABLE");
    }

    @Test
    void PAY_24c_psp_kapaliyken_iade_hakki_harcanmaz() {
        var event = testData.createEvent(
                "İade Konseri", "Salon",
                clock.instant().plus(Duration.ofDays(30)),
                clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(29)),
                6, "PUBLISHED", 60);
        var users = testData.users(50);
        Instant t0 = clock.instant();
        for (int i = 0; i < 50; i++) {
            var paid = testData.paidOrder(testData.pendingOrder(
                    testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1)))));
            markOrderRefundPendingSql(paid, RefundReason.USER_CANCELLED, t0, false);
            insertRefundSql(paid.attemptId(), paid.orderId(), RefundReason.USER_CANCELLED, paid.order().totalMinor(), t0);
        }

        psp.refundFail500();
        jobs.run("RefundJob", t0);

        assertThat(psp.calls("refunds")).isEqualTo(10);
        int tried = jdbc.sql("SELECT count(*) FROM refund WHERE try_count = 1").query(Integer.class).single();
        int untouched = jdbc.sql("SELECT count(*) FROM refund WHERE try_count = 0 AND next_try_at = :t0")
                .param("t0", ts(t0)).query(Integer.class).single();
        assertThat(tried).isEqualTo(10);
        assertThat(untouched).isEqualTo(40);
    }

    @Test
    void PAY_25_iade_gerceklesti_cevap_kayboldu() {
        var paid = testData.paidOrder();
        Instant r = clock.instant();
        markOrderRefundPendingSql(paid, RefundReason.USER_CANCELLED, r, false);
        insertRefundSql(paid.attemptId(), paid.orderId(), RefundReason.USER_CANCELLED, paid.order().totalMinor(), r);

        psp.refundSaveThenFail500Once();
        jobs.run("RefundJob", r);
        assertThat(singleRefundForOrder(paid.orderId()).status()).isEqualTo("REQUESTED");

        jobs.run("RefundJob", r.plus(Duration.ofMinutes(1)));
        messages.drain();

        assertThat(psp.calls("refunds", paid.attemptId().toString())).isEqualTo(2);
        assertThat(psp.refundedMinor()).isEqualTo(20_000L);
        assertThat(singleRefundForOrder(paid.orderId()).status()).isEqualTo("SUCCEEDED");
        assertThat(orderStatus(paid.orderId())).isEqualTo("REFUNDED");
        int outboxCount = jdbc.sql("SELECT count(*) FROM outbox_event WHERE type = 'payment.refunded' AND aggregate_id = :id")
                .param("id", paid.orderId()).query(Integer.class).single();
        assertThat(outboxCount).isEqualTo(1);
    }

    @Test
    void PAY_26_iade_istegi_mesaji_iki_kez_gelir() {
        var paid = testData.paidOrder();
        markOrderRefundPendingSql(paid, RefundReason.USER_CANCELLED, clock.instant(), false);
        var payload = new OrderRefundRequested(paid.orderId(), paid.attemptId(), paid.order().totalMinor(), RefundReason.USER_CANCELLED);
        UUID sameId = UUID.randomUUID();

        messages.deliver("order.refund-requested", sameId, "order.refund-requested", payload);
        messages.deliver("order.refund-requested", sameId, "order.refund-requested", payload);
        messages.deliver("order.refund-requested", UUID.randomUUID(), "order.refund-requested", payload);
        messages.awaitIdle(List.of(QueueNames.PAYMENT_REFUND_REQUESTED));

        assertThat(refundCount()).isEqualTo(1);
        assertThat(messages.dlqDepth(QueueNames.PAYMENT_REFUND_REQUESTED)).isZero();
    }

    @Test
    void PAY_31a_iade_istegi_mesaji_kaybolur() {
        var paid = testData.paidOrder();
        Instant t0 = clock.instant();
        markOrderRefundPendingSql(paid, RefundReason.USER_CANCELLED, t0, false);

        jobs.run("RefundJob", t0.plus(Duration.ofMinutes(4)));
        assertThat(refundCount()).isZero();

        clock.set(t0.plus(Duration.ofMinutes(5).plusSeconds(1)));
        jobs.run("RefundJob", clock.instant());

        assertThat(refundCount()).isEqualTo(1);
        var row = singleRefundForOrder(paid.orderId());
        assertThat(row.attemptId()).isEqualTo(paid.attemptId());
        assertThat(row.amountMinor()).isEqualTo(20_000L);
        assertThat(row.reason()).isEqualTo("USER_CANCELLED");

        messages.deliver("order.refund-requested", UUID.randomUUID(), "order.refund-requested",
                new OrderRefundRequested(paid.orderId(), paid.attemptId(), paid.order().totalMinor(), RefundReason.USER_CANCELLED));
        messages.awaitIdle(List.of(QueueNames.PAYMENT_REFUND_REQUESTED));

        jobs.run("RefundJob", clock.instant());
        assertThat(refundCount()).isEqualTo(1);
        assertThat(psp.refundedMinor()).isEqualTo(20_000L);
        assertThat(orderStatus(paid.orderId())).isEqualTo("REFUNDED");
    }

    @Test
    void PAY_31b_onde_bekleyen_cok_sayida_iade_varken_kaybolan_mesaj() {
        var event = testData.createEvent(
                "Sayfalama Konseri", "Salon",
                clock.instant().plus(Duration.ofDays(30)),
                clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(29)),
                6, "PUBLISHED", 160);
        var users = testData.users(151);
        Instant t0 = clock.instant();
        for (int i = 0; i < 150; i++) {
            var paid = testData.paidOrder(testData.pendingOrder(
                    testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1)))));
            markOrderRefundPendingSql(paid, RefundReason.USER_CANCELLED, t0, false);
            UUID rid = insertRefundSql(paid.attemptId(), paid.orderId(), RefundReason.USER_CANCELLED,
                    paid.order().totalMinor(), t0);
            jdbc.sql("UPDATE refund SET status = 'MANUAL_REVIEW', try_count = 6 WHERE id = :id").param("id", rid).update();
        }
        var lostOrder = testData.paidOrder(testData.pendingOrder(
                testData.activeHold(event, users.get(150), List.of(event.seatId(151)))));
        markOrderRefundPendingSql(lostOrder, RefundReason.USER_CANCELLED, t0.plus(Duration.ofMinutes(1)), false);

        clock.set(t0.plus(Duration.ofMinutes(7)));
        jobs.run("RefundJob", clock.instant());

        var lostRefund = singleRefundForOrder(lostOrder.orderId());
        assertThat(lostRefund.attemptId()).isEqualTo(lostOrder.attemptId());
        assertThat(lostRefund.status()).isEqualTo("SUCCEEDED");
        assertThat(orderStatus(lostOrder.orderId())).isEqualTo("REFUNDED");
    }

    @Test
    void GEN_12_elli_iadeden_biri_hata_verir() {
        var event = testData.createEvent(
                "Hata Konseri", "Salon",
                clock.instant().plus(Duration.ofDays(30)),
                clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(29)),
                6, "PUBLISHED", 60);
        var users = testData.users(50);
        Instant t0 = clock.instant();
        List<UUID> refundIds = new ArrayList<>(50);
        List<PaidOrderFixture> orders = new ArrayList<>(50);
        for (int i = 0; i < 50; i++) {
            var paid = testData.paidOrder(testData.pendingOrder(
                    testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1)))));
            markOrderRefundPendingSql(paid, RefundReason.USER_CANCELLED, t0, false);
            refundIds.add(insertRefundSql(paid.attemptId(), paid.orderId(), RefundReason.USER_CANCELLED,
                    paid.order().totalMinor(), t0));
            orders.add(paid);
        }
        UUID failingRefundId = refundIds.get(16);
        UUID failingOrderId = orders.get(16).orderId();
        faults.always("refund", "BEFORE UPDATE", "NEW.status = 'SUCCEEDED' AND OLD.id = '" + failingRefundId + "'");

        jobs.run("RefundJob", t0);

        int succeeded = jdbc.sql("SELECT count(*) FROM refund WHERE status = 'SUCCEEDED'").query(Integer.class).single();
        int refunded = jdbc.sql("SELECT count(*) FROM orders WHERE status = 'REFUNDED'").query(Integer.class).single();
        assertThat(succeeded).isEqualTo(49);
        assertThat(refunded).isEqualTo(49);
        var failedRow = singleRefundForOrder(failingOrderId);
        assertThat(failedRow.status()).isEqualTo("REQUESTED");
        assertThat(failedRow.tryCount()).isEqualTo(1);
        assertThat(failedRow.nextTryAt()).isEqualTo(t0.plus(Duration.ofMinutes(1)));
        assertThat(metrics.delta("job.failed", "job", "RefundJob")).isEqualTo(1.0);

        faults.clear();
        jobs.run("RefundJob", t0.plus(Duration.ofMinutes(1)));

        assertThat(singleRefundForOrder(failingOrderId).status()).isEqualTo("SUCCEEDED");
        assertThat(orderStatus(failingOrderId)).isEqualTo("REFUNDED");
        assertThat(psp.refundedMinor()).isEqualTo(50 * 10_000L);
    }
}
