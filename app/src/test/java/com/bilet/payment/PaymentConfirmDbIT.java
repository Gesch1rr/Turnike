package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.order.api.RefundReason;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("db")
class PaymentConfirmDbIT extends PaymentIntegrationTest {

    @Test
    void PAY_10_ayni_tahsilat_farkli_event_id_ile() {
        var attempt = testData.orderWithOpenAttempt();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());

        var first = psp.webhook("evt-first-10", "payment.captured", attempt.id().toString(),
                "psp_" + attempt.id(), attempt.amountMinor(), Map.of(), clock.instant());
        assertThat(first.status()).isEqualTo(200);
        assertThat(webhookOutcome("evt-first-10")).isEqualTo("APPLIED");

        for (int i = 1; i <= 20; i++) {
            var dup = psp.webhook("evt-dup-" + i, "payment.captured", attempt.id().toString(),
                    "psp_" + attempt.id(), attempt.amountMinor(), Map.of(), clock.instant());
            assertThat(dup.status()).isEqualTo(200);
            assertThat(webhookOutcome("evt-dup-" + i)).isEqualTo("IGNORED");
        }

        assertThat(webhookCount()).isEqualTo(21);
        assertThat(orderStatus(attempt.orderId())).isEqualTo("PAID");
        assertThat(refundCount()).isZero();
    }

    @Test
    void PAY_11b_sirasiz_webhook() {
        var attempt = testData.orderWithOpenAttempt();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());

        var cap = psp.webhook("evt-cap-11", "payment.captured", attempt.id().toString(),
                "psp_" + attempt.id(), attempt.amountMinor(), Map.of(), clock.instant());
        assertThat(cap.status()).isEqualTo(200);
        assertThat(webhookOutcome("evt-cap-11")).isEqualTo("APPLIED");

        var pending = psp.webhook("evt-pen-11", "payment.pending", attempt.id().toString(),
                "psp_" + attempt.id(), attempt.amountMinor(), Map.of(), clock.instant());
        var declined = psp.webhook("evt-dec-11", "payment.declined", attempt.id().toString(),
                "psp_" + attempt.id(), attempt.amountMinor(), Map.of(), clock.instant());

        assertThat(pending.status()).isEqualTo(200);
        assertThat(declined.status()).isEqualTo(200);
        assertThat(webhookOutcome("evt-pen-11")).isEqualTo("IGNORED");
        assertThat(webhookOutcome("evt-dec-11")).isEqualTo("IGNORED");
        assertThat(attemptStatus(attempt.id())).isEqualTo("CAPTURED");
        assertThat(orderStatus(attempt.orderId())).isEqualTo("PAID");
    }

    @Test
    void PAY_15_siparis_kapandiktan_sonra_gelen_para() {
        var event = testData.standardEvent();
        var hold1 = testData.activeHold(event, testData.u1(), List.of(event.seatId(1), event.seatId(2)));
        var order1 = testData.pendingOrder(hold1);
        var attempt1 = testData.orderWithOpenAttempt(order1);
        Instant t0 = clock.instant();

        psp.cancelFail500();
        clock.set(t0.plus(Duration.ofMinutes(12)));
        jobs.run("PaymentDeadlineJob", clock.instant());
        assertThat(orderStatus(order1.id())).isEqualTo("EXPIRED");

        var hold2 = testData.activeHold(event, testData.u2(), List.of(event.seatId(1), event.seatId(2)));
        var paid2 = testData.paidOrder(testData.pendingOrder(hold2));

        clock.set(t0.plus(Duration.ofMinutes(20)));
        psp.capture();
        psp.seedCaptured(attempt1.id().toString(), "psp_" + attempt1.id(), attempt1.amountMinor());
        var hook = psp.webhook("evt-late-15", "payment.captured", attempt1.id().toString(),
                "psp_" + attempt1.id(), attempt1.amountMinor(), Map.of(), clock.instant());
        assertThat(hook.status()).isEqualTo(200);

        jobs.run("RefundJob", clock.instant());

        assertThat(attemptStatus(attempt1.id())).isEqualTo("CAPTURED");
        var refund = singleRefundForOrder(order1.id());
        assertThat(refund.reason()).isEqualTo("LATE_PAYMENT");
        assertThat(refund.amountMinor()).isEqualTo(20_000L);
        assertThat(refund.status()).isEqualTo("SUCCEEDED");
        assertThat(orderStatus(order1.id())).isEqualTo("EXPIRED");
        assertThat(orderStatus(paid2.orderId())).isEqualTo("PAID");
        UUID seat1Hold = jdbc.sql("SELECT hold_id FROM event_seat WHERE id = :id")
                .param("id", event.seatId(1)).query(UUID.class).single();
        assertThat(seat1Hold).isEqualTo(paid2.holdId());
    }

    @Test
    void PAY_16a_iki_deneme_de_para_ceker() {
        var paid = testData.paidOrder();
        UUID firstAttemptId = UUID.randomUUID();
        jdbc.sql("INSERT INTO payment_attempt (id, order_id, client_key, request_hash, status, amount_minor, "
                        + "check_count, next_check_at, needs_review, created_at, updated_at) "
                        + "VALUES (:id, :o, 'first-cancelled-01', :h, 'CANCELLED', :amt, 2, :now, false, :now, :now)")
                .param("id", firstAttemptId).param("o", paid.orderId()).param("h", "0".repeat(64))
                .param("amt", paid.order().totalMinor()).param("now", ts(clock.instant())).update();
        psp.seedCaptured(firstAttemptId.toString(), "psp_" + firstAttemptId, paid.order().totalMinor());

        var hook = psp.webhook("evt-dup-16a", "payment.captured", firstAttemptId.toString(),
                "psp_" + firstAttemptId, paid.order().totalMinor(), Map.of(), clock.instant());
        assertThat(hook.status()).isEqualTo(200);

        jobs.run("RefundJob", clock.instant());

        assertThat(attemptStatus(firstAttemptId)).isEqualTo("CAPTURED");
        var refund = singleRefundForOrder(paid.orderId());
        assertThat(refund.attemptId()).isEqualTo(firstAttemptId);
        assertThat(refund.reason()).isEqualTo("DUPLICATE_PAYMENT");
        assertThat(refund.amountMinor()).isEqualTo(20_000L);
        assertThat(refund.status()).isEqualTo("SUCCEEDED");
        assertThat(orderStatus(paid.orderId())).isEqualTo("PAID");
        assertThat(orderPaidAttemptId(paid.orderId())).isEqualTo(paid.attemptId());
        assertThat(validTicketCount(paid.orderId())).isEqualTo(2);
    }

    @Test
    void PAY_16b_ilk_tahsilat_once_islenir() {
        var order = testData.pendingOrder();
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        Instant t0 = clock.instant();
        jdbc.sql("INSERT INTO payment_attempt (id, order_id, client_key, request_hash, status, amount_minor, "
                        + "check_count, next_check_at, needs_review, created_at, updated_at) "
                        + "VALUES (:id, :o, 'attempt-one-16b', :h, 'CANCELLED', :amt, 1, :now, false, :now, :now)")
                .param("id", firstId).param("o", order.id()).param("h", "1".repeat(64))
                .param("amt", order.totalMinor()).param("now", ts(t0)).update();
        jdbc.sql("INSERT INTO payment_attempt (id, order_id, client_key, request_hash, status, amount_minor, "
                        + "check_count, next_check_at, needs_review, created_at, updated_at) "
                        + "VALUES (:id, :o, 'attempt-two-16b', :h, 'INITIATED', :amt, 0, :next, false, :now, :now)")
                .param("id", secondId).param("o", order.id()).param("h", "2".repeat(64))
                .param("amt", order.totalMinor()).param("next", ts(t0.plusSeconds(10))).param("now", ts(t0)).update();
        psp.seedCaptured(firstId.toString(), "psp_" + firstId, order.totalMinor());
        psp.seedCaptured(secondId.toString(), "psp_" + secondId, order.totalMinor());

        psp.webhook("evt-16b-1", "payment.captured", firstId.toString(), "psp_" + firstId, order.totalMinor(), Map.of(), t0);
        psp.webhook("evt-16b-2", "payment.captured", secondId.toString(), "psp_" + secondId, order.totalMinor(), Map.of(), t0);

        assertThat(orderStatus(order.id())).isEqualTo("PAID");
        assertThat(orderPaidAttemptId(order.id())).isEqualTo(firstId);
        assertThat(validTicketCount(order.id())).isEqualTo(2);
        var refund = singleRefundForOrder(order.id());
        assertThat(refund.attemptId()).isEqualTo(secondId);
        assertThat(refund.reason()).isEqualTo("DUPLICATE_PAYMENT");
    }

    @Test
    void PAY_16c_mukerrer_iade_siparisi_refunded_yapmaz() {
        var paid = testData.paidOrder();
        Instant t0 = clock.instant();
        UUID dupAttemptId = UUID.randomUUID();
        jdbc.sql("INSERT INTO payment_attempt (id, order_id, client_key, request_hash, status, amount_minor, "
                        + "captured_minor, psp_payment_id, check_count, next_check_at, needs_review, created_at, updated_at) "
                        + "VALUES (:id, :o, 'dup-attempt-16c', :h, 'CAPTURED', :amt, :amt, :psp, 0, :now, false, :now, :now)")
                .param("id", dupAttemptId).param("o", paid.orderId()).param("h", "3".repeat(64))
                .param("amt", paid.order().totalMinor()).param("psp", "psp_" + dupAttemptId).param("now", ts(t0)).update();
        psp.seedCaptured(dupAttemptId.toString(), "psp_" + dupAttemptId, paid.order().totalMinor());
        UUID dupRefundId = insertRefundSql(dupAttemptId, paid.orderId(), RefundReason.DUPLICATE_PAYMENT, paid.order().totalMinor(), t0);

        markOrderRefundPendingSql(paid, RefundReason.USER_CANCELLED, t0, true);

        jobs.run("RefundJob", t0);

        String dupRefundStatus = jdbc.sql("SELECT status FROM refund WHERE id = :id").param("id", dupRefundId).query(String.class).single();
        assertThat(dupRefundStatus).isEqualTo("SUCCEEDED");
        assertThat(orderStatus(paid.orderId())).isEqualTo("REFUND_PENDING");

        messages.drain();
        jobs.run("RefundJob", t0);
        messages.drain();

        assertThat(orderStatus(paid.orderId())).isEqualTo("REFUNDED");
        assertThat(psp.refundedMinor()).isEqualTo(40_000L);
    }
}
