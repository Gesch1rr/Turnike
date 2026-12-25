package com.bilet.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.SeatConflictException;
import com.bilet.order.api.ConfirmResult;
import com.bilet.order.api.OrderStatus;
import com.bilet.order.api.OverdueOrder;
import com.bilet.order.api.RefundCandidate;
import com.bilet.order.api.RefundReason;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.IllegalTransactionStateException;

@Tag("db")
class OrderPaymentApiDbIT extends OrderTestSupport {

    @Test
    void ORD_13a_onayda_koltuk_sayisi_tutmaz() {
        var attempt = testData.orderWithOpenAttempt();
        long seat1 = attempt.order().hold().seatIds().get(0);
        long seat2 = attempt.order().hold().seatIds().get(1);

        jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL, hold_expires_at = NULL WHERE id = :id")
                .param("id", seat2)
                .update();

        assertThatThrownBy(() -> txTemplate.executeWithoutResult(s -> {
            orderPaymentApi.lock(attempt.orderId());
            jdbc.sql("UPDATE payment_attempt SET status = 'CAPTURED', captured_minor = :amt, updated_at = :now WHERE id = :id")
                    .param("amt", attempt.amountMinor())
                    .param("now", ts(clock.instant()))
                    .param("id", attempt.id())
                    .update();
            orderPaymentApi.confirm(attempt.orderId(), attempt.id(), attempt.amountMinor(), clock.instant());
        })).isInstanceOf(SeatConflictException.class);

        assertThat(orderStatus(attempt.orderId())).isEqualTo("PENDING_PAYMENT");
        assertThat(jdbc.sql("SELECT status FROM payment_attempt WHERE id = :id").param("id", attempt.id()).query(String.class).single())
                .isEqualTo("INITIATED");

        txTemplate.executeWithoutResult(s -> {
            jdbc.sql("UPDATE payment_attempt SET status = 'CAPTURED', captured_minor = :amt, updated_at = :now WHERE id = :id")
                    .param("amt", attempt.amountMinor())
                    .param("now", ts(clock.instant()))
                    .param("id", attempt.id())
                    .update();
            orderPaymentApi.closeForSeatConflict(attempt.orderId(), clock.instant());
            insertRefundSql(attempt.id(), attempt.orderId(), RefundReason.SEAT_CONFLICT, attempt.amountMinor(), clock.instant());
        });

        assertThat(orderStatus(attempt.orderId())).isEqualTo("CANCELLED");
        assertThat(orderCloseReason(attempt.orderId())).isEqualTo("SEAT_CONFLICT");
        assertThat(jdbc.sql("SELECT paid_attempt_id FROM orders WHERE id = :id").param("id", attempt.orderId()).query(UUID.class).optional())
                .isEmpty();
        assertThat(jdbc.sql("SELECT status FROM seat_hold WHERE id = :id").param("id", attempt.order().holdId()).query(String.class).single())
                .isEqualTo("RELEASED");
        assertThat(seatStatus(seat1)).isEqualTo("AVAILABLE");
        assertThat(jdbc.sql("SELECT count(*) FROM ticket WHERE order_id = :id").param("id", attempt.orderId()).query(Integer.class).single())
                .isZero();
        assertThat(outboxCount("order.paid", attempt.orderId())).isZero();
    }

    @Test
    void ORD_13b_canli_bilet_kisiti_patlar() {
        var event = testData.standardEvent();
        var u1 = testData.u1();
        var u2 = testData.u2();
        long seat1 = event.seatId(1);
        long seat2 = event.seatId(2);

        var u2Paid = testData.paidOrder(testData.pendingOrder(testData.activeHold(event, u2, List.of(seat1))));
        assertThat(api.asUser(u2.id()).post("/orders/" + u2Paid.orderId() + "/cancel", cancelBody("PAID")).status()).isEqualTo(200);
        txTemplate.executeWithoutResult(s -> {
            insertRefundSql(u2Paid.attemptId(), u2Paid.orderId(), RefundReason.USER_CANCELLED, 10_000L, clock.instant());
            jdbc.sql("UPDATE refund SET status = 'SUCCEEDED' WHERE attempt_id = :id").param("id", u2Paid.attemptId()).update();
            orderPaymentApi.markRefunded(u2Paid.orderId(), u2Paid.attemptId(), clock.instant());
        });

        var u1Attempt = testData.orderWithOpenAttempt(
                testData.pendingOrder(testData.activeHold(event, u1, List.of(seat1, seat2))));

        jdbc.sql("UPDATE ticket SET status = 'VALID', voided_at = NULL WHERE order_id = :id")
                .param("id", u2Paid.orderId()).update();

        try {
            assertThatThrownBy(() -> txTemplate.executeWithoutResult(s -> {
                orderPaymentApi.lock(u1Attempt.orderId());
                jdbc.sql("UPDATE payment_attempt SET status = 'CAPTURED', captured_minor = :amt, updated_at = :now WHERE id = :id")
                        .param("amt", u1Attempt.amountMinor())
                        .param("now", ts(clock.instant()))
                        .param("id", u1Attempt.id())
                        .update();
                orderPaymentApi.confirm(u1Attempt.orderId(), u1Attempt.id(), u1Attempt.amountMinor(), clock.instant());
            })).isInstanceOf(SeatConflictException.class);

            txTemplate.executeWithoutResult(s -> {
                jdbc.sql("UPDATE payment_attempt SET status = 'CAPTURED', captured_minor = :amt, updated_at = :now WHERE id = :id")
                        .param("amt", u1Attempt.amountMinor())
                        .param("now", ts(clock.instant()))
                        .param("id", u1Attempt.id())
                        .update();
                orderPaymentApi.closeForSeatConflict(u1Attempt.orderId(), clock.instant());
                insertRefundSql(u1Attempt.id(), u1Attempt.orderId(), RefundReason.SEAT_CONFLICT, u1Attempt.amountMinor(), clock.instant());
            });

            assertThat(orderStatus(u1Attempt.orderId())).isEqualTo("CANCELLED");
            assertThat(orderCloseReason(u1Attempt.orderId())).isEqualTo("SEAT_CONFLICT");
            assertThat(jdbc.sql("SELECT count(*) FROM ticket WHERE order_id = :id").param("id", u1Attempt.orderId()).query(Integer.class).single())
                    .isZero();
            assertThat(seatStatus(seat1)).isEqualTo("AVAILABLE");
            assertThat(seatStatus(seat2)).isEqualTo("AVAILABLE");
        } finally {
            jdbc.sql("UPDATE ticket SET status = 'VOID', voided_at = :now WHERE order_id = :id")
                    .param("now", ts(clock.instant()))
                    .param("id", u2Paid.orderId())
                    .update();
        }
    }

    @Test
    void orderPaymentApi_mandatory_ve_sorgu_kurallari() {
        var order = testData.pendingOrder();
        Instant now = clock.instant();

        assertThatThrownBy(() -> orderPaymentApi.lock(order.id())).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> orderPaymentApi.requirePayable(order.id(), now)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> orderPaymentApi.confirm(order.id(), UUID.randomUUID(), 20_000L, now)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> orderPaymentApi.closeForSeatConflict(order.id(), now)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> orderPaymentApi.expire(order.id(), now)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> orderPaymentApi.markRefunded(order.id(), UUID.randomUUID(), now)).isInstanceOf(IllegalTransactionStateException.class);

        assertThat(orderQueryApi.get(order.id()).status()).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThatThrownBy(() -> orderQueryApi.get(UUID.randomUUID()))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo(ErrorCode.NOT_FOUND);

        List<OverdueOrder> beforeDeadline = orderPaymentApi.findOverdue(order.paymentDeadline().minusMillis(1), null, 10);
        assertThat(beforeDeadline).isEmpty();
        List<OverdueOrder> atDeadline = orderPaymentApi.findOverdue(order.paymentDeadline(), null, 10);
        assertThat(atDeadline).extracting(OverdueOrder::id).containsExactly(order.id());
        assertThat(orderPaymentApi.findOverdue(order.paymentDeadline(), order.id(), 10)).isEmpty();

        assertThatThrownBy(() -> txTemplate.executeWithoutResult(
                s -> orderPaymentApi.requirePayable(order.id(), order.paymentDeadline())))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo(ErrorCode.ORDER_EXPIRED);
    }

    @Test
    void orderPaymentApi_tutar_uyusmazligi_ve_markRefunded_korumasi() {
        var attempt = testData.orderWithOpenAttempt();
        Instant now = clock.instant();

        ConfirmResult mismatch = captureAndConfirm(attempt.orderId(), attempt.id(), 19_900L, now);
        assertThat(mismatch).isEqualTo(new ConfirmResult.Rejected(RefundReason.AMOUNT_MISMATCH));
        assertThat(orderStatus(attempt.orderId())).isEqualTo("PENDING_PAYMENT");

        UUID secondAttempt = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO payment_attempt (id, order_id, client_key, request_hash, status, amount_minor, check_count, next_check_at, needs_review, created_at, updated_at)
                VALUES (:id, :oid, 'key-second-01', 'hash', 'INITIATED', 20000, 0, :now, false, :now, :now)
                """)
                .param("id", secondAttempt).param("oid", attempt.orderId()).param("now", ts(now)).update();
        assertThat(captureAndConfirm(attempt.orderId(), secondAttempt, 20_000L, now))
                .isEqualTo(new ConfirmResult.Confirmed());

        assertThat(api.asUser(attempt.userId()).post("/orders/" + attempt.orderId() + "/cancel", cancelBody("PAID")).status())
                .isEqualTo(200);

        List<RefundCandidate> pending = orderPaymentApi.findRefundPending(now.plusSeconds(1), null, 10);
        assertThat(pending).hasSize(1);
        assertThat(pending.getFirst().orderId()).isEqualTo(attempt.orderId());
        assertThat(pending.getFirst().attemptId()).isEqualTo(secondAttempt);
        assertThat(pending.getFirst().reason()).isEqualTo(RefundReason.USER_CANCELLED);

        txTemplate.executeWithoutResult(s -> orderPaymentApi.markRefunded(attempt.orderId(), attempt.id(), now));
        assertThat(orderStatus(attempt.orderId())).isEqualTo("REFUND_PENDING");

        txTemplate.executeWithoutResult(s -> {
            insertRefundSql(secondAttempt, attempt.orderId(), RefundReason.USER_CANCELLED, 20_000L, now);
            jdbc.sql("UPDATE refund SET status = 'SUCCEEDED' WHERE attempt_id = :id").param("id", secondAttempt).update();
            orderPaymentApi.markRefunded(attempt.orderId(), secondAttempt, now);
        });
        assertThat(orderStatus(attempt.orderId())).isEqualTo("REFUNDED");
    }
}
