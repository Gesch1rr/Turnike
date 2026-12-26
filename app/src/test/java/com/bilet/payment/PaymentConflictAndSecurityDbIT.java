package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import com.bilet.order.api.RefundReason;
import com.bilet.support.RaceRunner;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("db")
class PaymentConflictAndSecurityDbIT extends PaymentIntegrationTest {

    @Test
    void PAY_17_cekilen_tutar_eksik() {
        var order = testData.pendingOrder();
        psp.captureAmount(19_900L);

        var first = postPayment(order.userId(), order.id(), "wrong-amt-001", "tok_wrong_amount");
        assertThat(first.status()).isEqualTo(201);
        assertThat(first.json().get("orderStatus").asString()).isEqualTo("PENDING_PAYMENT");
        UUID firstId = UUID.fromString(first.json().get("attemptId").asString());

        long capturedMinor = jdbc.sql("SELECT captured_minor FROM payment_attempt WHERE id = :id")
                .param("id", firstId).query(Long.class).single();
        assertThat(capturedMinor).isEqualTo(19_900L);
        var refund = singleRefundForOrder(order.id());
        assertThat(refund.reason()).isEqualTo("AMOUNT_MISMATCH");
        assertThat(refund.amountMinor()).isEqualTo(19_900L);
        assertThat(logs.containsError(order.id().toString())).isTrue();
        assertThat(orderStatus(order.id())).isEqualTo("PENDING_PAYMENT");
        assertThat(ticketCount(order.id())).isZero();

        psp.capture();
        var second = postPayment(order.userId(), order.id(), "right-amt-002", "tok_ok");
        assertThat(second.status()).isEqualTo(201);
        assertThat(orderStatus(order.id())).isEqualTo("PAID");
    }

    @Test
    void PAY_27a_cancelled_denemeye_sonradan_captured_gelir() {
        var order = testData.pendingOrder();
        UUID attemptId = UUID.randomUUID();
        Instant t0 = clock.instant();
        jdbc.sql("INSERT INTO payment_attempt (id, order_id, client_key, request_hash, status, amount_minor, "
                        + "check_count, next_check_at, needs_review, created_at, updated_at) "
                        + "VALUES (:id, :o, 'cancelled-27a', :h, 'CANCELLED', :amt, 1, :now, false, :now, :now)")
                .param("id", attemptId).param("o", order.id()).param("h", "4".repeat(64))
                .param("amt", order.totalMinor()).param("now", ts(t0)).update();
        psp.seedCaptured(attemptId.toString(), "psp_" + attemptId, order.totalMinor());

        var hook = psp.webhook("evt-27a", "payment.captured", attemptId.toString(),
                "psp_" + attemptId, order.totalMinor(), Map.of(), t0);
        assertThat(hook.status()).isEqualTo(200);
        assertThat(attemptStatus(attemptId)).isEqualTo("CAPTURED");
        assertThat(orderStatus(order.id())).isEqualTo("PAID");
        assertThat(validTicketCount(order.id())).isEqualTo(2);
        assertThat(refundCount()).isZero();
    }

    @Test
    void PAY_27b_declined_denemeye_captured_gelir_siparis_kapanmis() {
        var order = testData.pendingOrder();
        UUID attemptId = UUID.randomUUID();
        Instant t0 = clock.instant();
        jdbc.sql("INSERT INTO payment_attempt (id, order_id, client_key, request_hash, status, amount_minor, "
                        + "decline_code, check_count, next_check_at, needs_review, created_at, updated_at) "
                        + "VALUES (:id, :o, 'declined-27b', :h, 'DECLINED', :amt, 'declined', 0, :now, false, :now, :now)")
                .param("id", attemptId).param("o", order.id()).param("h", "5".repeat(64))
                .param("amt", order.totalMinor()).param("now", ts(t0)).update();
        jdbc.sql("UPDATE orders SET status = 'CANCELLED', close_reason = 'USER_CANCELLED', updated_at = :now WHERE id = :id")
                .param("now", ts(t0)).param("id", order.id()).update();
        jdbc.sql("UPDATE seat_hold SET status = 'RELEASED', updated_at = :now WHERE id = :id")
                .param("now", ts(t0)).param("id", order.holdId()).update();
        jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL, hold_expires_at = NULL "
                        + "WHERE hold_id = :id")
                .param("id", order.holdId()).update();
        psp.seedCaptured(attemptId.toString(), "psp_" + attemptId, order.totalMinor());

        var hook = psp.webhook("evt-27b", "payment.captured", attemptId.toString(),
                "psp_" + attemptId, order.totalMinor(), Map.of(), t0);
        assertThat(hook.status()).isEqualTo(200);
        assertThat(attemptStatus(attemptId)).isEqualTo("CAPTURED");
        assertThat(orderStatus(order.id())).isEqualTo("CANCELLED");
        var refund = singleRefundForOrder(order.id());
        assertThat(refund.reason()).isEqualTo("LATE_PAYMENT");
    }

    @Test
    void PAY_28b_token_hicbir_yerde_kalmaz() {
        logs.setLevel("com.bilet", Level.DEBUG);
        String secretToken = "tok_gizli_4242";
        var event = testData.standardEvent();
        var users = testData.users(3);
        var o1 = testData.pendingOrder(testData.activeHold(event, users.get(0), List.of(event.seatId(1))));
        var o2 = testData.pendingOrder(testData.activeHold(event, users.get(1), List.of(event.seatId(2))));
        var o3 = testData.pendingOrder(testData.activeHold(event, users.get(2), List.of(event.seatId(3))));

        psp.capture();
        var r1 = postPayment(o1.userId(), o1.id(), "sec-key-0001", secretToken);
        psp.fail500();
        var r2 = postPayment(o2.userId(), o2.id(), "sec-key-0002", secretToken);
        psp.hang();
        var r3 = postPayment(o3.userId(), o3.id(), "sec-key-0003", secretToken);

        assertThat(r1.status()).isEqualTo(201);
        assertThat(r2.status()).isEqualTo(202);
        assertThat(r3.status()).isEqualTo(202);
        assertThat(r1.body()).doesNotContain(secretToken);
        assertThat(r2.body()).doesNotContain(secretToken);
        assertThat(r3.body()).doesNotContain(secretToken);
        assertThat(logs.contains(secretToken)).isFalse();

        List<String[]> textColumns = jdbc.sql(
                        "SELECT table_name, column_name FROM information_schema.columns "
                                + "WHERE table_schema = 'public' AND data_type IN ('text', 'jsonb')")
                .query((rs, rn) -> new String[]{rs.getString("table_name"), rs.getString("column_name")})
                .list();
        for (String[] col : textColumns) {
            int found = jdbc.sql("SELECT count(*) FROM " + col[0] + " WHERE " + col[1] + "::text LIKE :needle")
                    .param("needle", "%" + secretToken + "%")
                    .query(Integer.class).single();
            assertThat(found).as("%s.%s must not contain token", col[0], col[1]).isZero();
        }
    }

    @Test
    void ORD_13a_onayda_koltuk_sayisi_tutmaz() {
        var attempt = testData.orderWithOpenAttempt();
        long seat2 = attempt.order().hold().seatIds().get(1);
        long seat1 = attempt.order().hold().seatIds().get(0);
        jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL, hold_expires_at = NULL "
                        + "WHERE id = :id")
                .param("id", seat2).update();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());

        var r1 = psp.webhook("evt-ord13a", "payment.captured", attempt.id().toString(),
                "psp_" + attempt.id(), attempt.amountMinor(), Map.of(), clock.instant());
        var r2 = psp.webhook("evt-ord13a", "payment.captured", attempt.id().toString(),
                "psp_" + attempt.id(), attempt.amountMinor(), Map.of(), clock.instant());

        assertThat(r1.status()).isEqualTo(200);
        assertThat(r2.status()).isEqualTo(200);
        assertThat(attemptStatus(attempt.id())).isEqualTo("CAPTURED");
        long capturedMinor = jdbc.sql("SELECT captured_minor FROM payment_attempt WHERE id = :id")
                .param("id", attempt.id()).query(Long.class).single();
        assertThat(capturedMinor).isEqualTo(20_000L);
        assertThat(webhookCount()).isEqualTo(1);

        var refund = singleRefundForOrder(attempt.orderId());
        assertThat(refund.reason()).isEqualTo("SEAT_CONFLICT");
        assertThat(refund.amountMinor()).isEqualTo(20_000L);
        assertThat(refund.status()).isEqualTo("REQUESTED");

        assertThat(orderStatus(attempt.orderId())).isEqualTo("CANCELLED");
        assertThat(orderCloseReason(attempt.orderId())).isEqualTo("SEAT_CONFLICT");
        assertThat(orderPaidAttemptId(attempt.orderId())).isNull();
        String holdStatus = jdbc.sql("SELECT status FROM seat_hold WHERE id = :id")
                .param("id", attempt.order().holdId()).query(String.class).single();
        assertThat(holdStatus).isEqualTo("RELEASED");
        String seat1Status = jdbc.sql("SELECT status FROM event_seat WHERE id = :id")
                .param("id", seat1).query(String.class).single();
        assertThat(seat1Status).isEqualTo("AVAILABLE");
        assertThat(ticketCount(attempt.orderId())).isZero();
        int paidOutbox = jdbc.sql("SELECT count(*) FROM outbox_event WHERE type = 'order.paid' AND aggregate_id = :id")
                .param("id", attempt.orderId()).query(Integer.class).single();
        assertThat(paidOutbox).isZero();
        assertThat(logs.containsError(attempt.orderId().toString())).isTrue();
        assertThat(metrics.delta("invariant.violation")).isEqualTo(1.0);
    }

    @Test
    void ORD_13a_farkli_event_id_eszamanli_webhooklar_tek_telafi_yapar() throws Exception {
        var attempt = testData.orderWithOpenAttempt();
        long seat2 = attempt.order().hold().seatIds().get(1);
        jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL, hold_expires_at = NULL "
                        + "WHERE id = :id")
                .param("id", seat2).update();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());

        Map<String, Integer> counts = RaceRunner.race(10, i ->
                psp.webhook("evt-ord13a-concurrent-" + i, "payment.captured", attempt.id().toString(),
                        "psp_" + attempt.id(), attempt.amountMinor(), Map.of(), clock.instant()).summary());

        assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of("200", 10));
        assertThat(refundCount()).isEqualTo(1);
        assertThat(singleRefundForOrder(attempt.orderId()).reason()).isEqualTo("SEAT_CONFLICT");
        assertThat(metrics.delta("invariant.violation")).isEqualTo(1.0);
        int applied = jdbc.sql("SELECT count(*) FROM psp_webhook WHERE outcome = 'APPLIED'").query(Integer.class).single();
        int ignored = jdbc.sql("SELECT count(*) FROM psp_webhook WHERE outcome = 'IGNORED'").query(Integer.class).single();
        assertThat(applied).isEqualTo(1);
        assertThat(ignored).isEqualTo(9);
        long orderErrorLogs = logs.errors().stream().filter(m -> m.contains(attempt.orderId().toString())).count();
        assertThat(orderErrorLogs).isEqualTo(1L);
    }

    @Test
    void ORD_13b_canli_bilet_kisiti_patlar() {
        var event = testData.standardEvent();
        var paid2 = testData.paidOrder(testData.pendingOrder(
                testData.activeHold(event, testData.u2(), List.of(event.seatId(1)))));
        markOrderRefundPendingSql(paid2, RefundReason.USER_CANCELLED, clock.instant(), false);
        insertRefundSql(paid2.attemptId(), paid2.orderId(), RefundReason.USER_CANCELLED,
                paid2.order().totalMinor(), clock.instant());

        var attempt1 = testData.orderWithOpenAttempt(testData.pendingOrder(
                testData.activeHold(event, testData.u1(), List.of(event.seatId(1), event.seatId(2)))));
        jdbc.sql("UPDATE ticket SET status = 'VALID', voided_at = NULL WHERE order_id = :id")
                .param("id", paid2.orderId()).update();
        psp.seedCaptured(attempt1.id().toString(), "psp_" + attempt1.id(), attempt1.amountMinor());

        try {
            var r = psp.webhook("evt-ord13b", "payment.captured", attempt1.id().toString(),
                    "psp_" + attempt1.id(), attempt1.amountMinor(), Map.of(), clock.instant());
            assertThat(r.status()).isEqualTo(200);
            assertThat(attemptStatus(attempt1.id())).isEqualTo("CAPTURED");
            assertThat(orderStatus(attempt1.orderId())).isEqualTo("CANCELLED");
            assertThat(orderCloseReason(attempt1.orderId())).isEqualTo("SEAT_CONFLICT");
            assertThat(ticketCount(attempt1.orderId())).isZero();
            assertThat(singleRefundForOrder(attempt1.orderId()).reason()).isEqualTo("SEAT_CONFLICT");
            assertThat(metrics.delta("invariant.violation")).isEqualTo(1.0);
        } finally {
            jdbc.sql("UPDATE ticket SET status = 'VOID', voided_at = :now WHERE order_id = :id")
                    .param("now", ts(clock.instant())).param("id", paid2.orderId()).update();
        }
    }
}
