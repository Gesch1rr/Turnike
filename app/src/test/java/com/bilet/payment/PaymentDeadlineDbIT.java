package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.messaging.api.QueueNames;
import com.bilet.support.TestFixtures.AttemptFixture;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("db")
class PaymentDeadlineDbIT extends PaymentIntegrationTest {

    @Test
    void PAY_18a_sure_doldu_psp_iptali_kabul_eder() {
        var event = testData.standardEvent();
        var orderWithAttempt = testData.pendingOrder(testData.activeHold(event, testData.u1(), List.of(event.seatId(1))));
        var attempt = testData.orderWithOpenAttempt(orderWithAttempt);
        var orderWithoutAttempt = testData.pendingOrder(testData.activeHold(event, testData.u2(), List.of(event.seatId(2))));
        Instant deadline = orderWithAttempt.paymentDeadline();
        psp.seedPending(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());

        jobs.run("PaymentDeadlineJob", deadline);
        assertThat(orderStatus(orderWithoutAttempt.id())).isEqualTo("EXPIRED");
        assertThat(orderStatus(orderWithAttempt.id())).isEqualTo("PENDING_PAYMENT");
        assertThat(psp.calls("cancel")).isZero();

        jobs.run("PaymentDeadlineJob", deadline.plusSeconds(30).minusMillis(1));
        assertThat(orderStatus(orderWithAttempt.id())).isEqualTo("PENDING_PAYMENT");
        assertThat(psp.calls("cancel")).isZero();

        jobs.run("PaymentDeadlineJob", deadline.plusSeconds(30));
        assertThat(psp.calls("cancel", attempt.id().toString())).isEqualTo(1);
        assertThat(attemptStatus(attempt.id())).isEqualTo("CANCELLED");
        assertThat(orderStatus(orderWithAttempt.id())).isEqualTo("EXPIRED");
        assertThat(orderCloseReason(orderWithAttempt.id())).isEqualTo("DEADLINE");
        String seat1 = jdbc.sql("SELECT status FROM event_seat WHERE id = :id")
                .param("id", event.seatId(1)).query(String.class).single();
        assertThat(seat1).isEqualTo("AVAILABLE");
    }

    @Test
    void PAY_18b_sure_doldu_psp_cekildi_der() {
        var attempt = testData.orderWithOpenAttempt();
        Instant deadline = attempt.order().paymentDeadline();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());

        jobs.run("PaymentDeadlineJob", deadline.plusSeconds(30));

        assertThat(psp.calls("cancel", attempt.id().toString())).isEqualTo(1);
        assertThat(orderStatus(attempt.orderId())).isEqualTo("PAID");
        assertThat(attemptStatus(attempt.id())).isEqualTo("CAPTURED");
        assertThat(validTicketCount(attempt.orderId())).isEqualTo(2);
        assertThat(refundCount()).isZero();
    }

    @Test
    void PAY_18c_pspye_ayni_anda_en_cok_10_iptal_cagrisi() {
        var event = testData.createEvent(
                "Toplu İptal", "Salon",
                clock.instant().plus(Duration.ofDays(30)),
                clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(29)),
                6, "PUBLISHED", 40);
        var users = testData.users(30);
        List<AttemptFixture> attempts = new ArrayList<>(30);
        for (int i = 0; i < 30; i++) {
            var order = testData.pendingOrder(testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1))));
            var attempt = testData.orderWithOpenAttempt(order);
            psp.seedPending(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());
            attempts.add(attempt);
        }
        Instant deadline = attempts.getFirst().order().paymentDeadline();
        psp.cancelDelay(Duration.ofMillis(200));

        jobs.run("PaymentDeadlineJob", deadline.plusSeconds(40));

        assertThat(psp.maxConcurrentCancels()).isLessThanOrEqualTo(10);
        assertThat(psp.calls("cancel")).isEqualTo(30);
        for (AttemptFixture a : attempts) {
            assertThat(orderStatus(a.orderId())).isEqualTo("EXPIRED");
        }
    }

    @Test
    void PAY_19_sure_doldu_psp_cevap_vermiyor() {
        var attempt = testData.orderWithOpenAttempt();
        Instant deadline = attempt.order().paymentDeadline();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());
        psp.fail500();

        jobs.run("PaymentDeadlineJob", deadline.plusSeconds(30));
        assertThat(orderStatus(attempt.orderId())).isEqualTo("PENDING_PAYMENT");
        assertThat(psp.calls("cancel", attempt.id().toString())).isEqualTo(1);

        jobs.run("PaymentDeadlineJob", deadline.plusSeconds(119));
        assertThat(orderStatus(attempt.orderId())).isEqualTo("PENDING_PAYMENT");
        assertThat(psp.calls("cancel", attempt.id().toString())).isEqualTo(2);

        clock.set(deadline.plusSeconds(121));
        jobs.run("PaymentDeadlineJob", clock.instant());
        assertThat(psp.calls("cancel", attempt.id().toString())).isEqualTo(3);
        assertThat(metrics.delta("job.failed", "job", "PaymentDeadlineJob")).isEqualTo(3.0);
        assertThat(orderStatus(attempt.orderId())).isEqualTo("EXPIRED");
        assertThat(attemptStatus(attempt.id())).isEqualTo("INITIATED");
        int avail = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :e AND status = 'AVAILABLE'")
                .param("e", attempt.eventId()).query(Integer.class).single();
        assertThat(avail).isEqualTo(12);

        messages.drain();
        assertThat(messages.dlqDepth(QueueNames.PAYMENT_ORDER_CLOSED)).isZero();

        psp.capture();
        jobs.run("PaymentReconcileJob", clock.instant().plusSeconds(10));
        assertThat(attemptStatus(attempt.id())).isEqualTo("CAPTURED");
        var refund = singleRefundForOrder(attempt.orderId());
        assertThat(refund.reason()).isEqualTo("LATE_PAYMENT");
    }

    @Test
    void PAY_20_sure_gecmis_siparis_henuz_kapanmamis() {
        var attempt = testData.orderWithOpenAttempt();
        Instant deadline = attempt.order().paymentDeadline();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());

        clock.set(deadline.plusSeconds(20));
        var hook = psp.webhook("evt-pay20", "payment.captured", attempt.id().toString(),
                "psp_" + attempt.id(), attempt.amountMinor(), Map.of(), clock.instant());
        assertThat(hook.status()).isEqualTo(200);

        jobs.run("PaymentDeadlineJob", clock.instant());
        assertThat(orderStatus(attempt.orderId())).isEqualTo("PAID");
        assertThat(validTicketCount(attempt.orderId())).isEqualTo(2);
        assertThat(refundCount()).isZero();
    }

    @Test
    void PAY_30_deneme_24_saat_sonucsuz_kalir() {
        var attempt = testData.orderWithOpenAttempt();
        Instant t0 = clock.instant();
        jdbc.sql("UPDATE orders SET status = 'EXPIRED', close_reason = 'DEADLINE', updated_at = :now WHERE id = :id")
                .param("now", ts(t0)).param("id", attempt.orderId()).update();
        jdbc.sql("UPDATE seat_hold SET status = 'EXPIRED', updated_at = :now WHERE id = :id")
                .param("now", ts(t0)).param("id", attempt.order().holdId()).update();
        jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL, hold_expires_at = NULL "
                        + "WHERE hold_id = :id")
                .param("id", attempt.order().holdId()).update();

        psp.fail500();

        jobs.run("PaymentReconcileJob", t0.plus(Duration.ofHours(23).plusMinutes(59)));
        assertThat(psp.calls("status", attempt.id().toString())).isEqualTo(1);
        boolean nr1 = jdbc.sql("SELECT needs_review FROM payment_attempt WHERE id = :id")
                .param("id", attempt.id()).query(Boolean.class).single();
        assertThat(nr1).isFalse();

        jobs.run("PaymentReconcileJob", t0.plus(Duration.ofHours(24).plusMinutes(1)));
        assertThat(psp.calls("status", attempt.id().toString())).isEqualTo(2);
        boolean nr2 = jdbc.sql("SELECT needs_review FROM payment_attempt WHERE id = :id")
                .param("id", attempt.id()).query(Boolean.class).single();
        assertThat(nr2).isTrue();
        assertThat(metrics.delta("payment.needs_review")).isEqualTo(1.0);

        jobs.run("PaymentReconcileJob", t0.plus(Duration.ofHours(24).plusMinutes(20)));
        assertThat(psp.calls("status", attempt.id().toString())).isEqualTo(2);

        jobs.run("PaymentReconcileJob", t0.plus(Duration.ofHours(48).plusMinutes(2)));
        assertThat(psp.calls("status", attempt.id().toString())).isEqualTo(3);
        assertThat(metrics.delta("job.failed", "job", "PaymentReconcileJob")).isEqualTo(3.0);

        psp.capture();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());
        clock.set(t0.plus(Duration.ofHours(48).plusMinutes(3)));
        var hook = psp.webhook("evt-pay30", "payment.captured", attempt.id().toString(),
                "psp_" + attempt.id(), attempt.amountMinor(), Map.of(), clock.instant());
        assertThat(hook.status()).isEqualTo(200);
        assertThat(attemptStatus(attempt.id())).isEqualTo("CAPTURED");
        assertThat(singleRefundForOrder(attempt.orderId()).reason()).isEqualTo("LATE_PAYMENT");
    }

    @Test
    void PAY_33_uygulama_sure_bitiminde_kapaliydi() {
        var attempt = testData.orderWithOpenAttempt();
        Instant deadline = attempt.order().paymentDeadline();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());

        clock.set(deadline.plus(Duration.ofMinutes(3)));
        jobs.run("PaymentDeadlineJob", clock.instant());

        assertThat(psp.calls("cancel", attempt.id().toString())).isEqualTo(1);
        assertThat(orderStatus(attempt.orderId())).isEqualTo("PAID");
        assertThat(validTicketCount(attempt.orderId())).isEqualTo(2);
        assertThat(refundCount()).isZero();
    }
}
