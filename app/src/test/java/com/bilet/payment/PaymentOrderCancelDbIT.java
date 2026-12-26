package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.TestFixtures.AttemptFixture;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("db")
class PaymentOrderCancelDbIT extends PaymentOrderFlowSupport {

    @Test
    void ORD_06a_odeme_beklerken_iptal_psp_iptali_kabul_eder() {
        var attempt = testData.orderWithOpenAttempt();
        psp.seedPending(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());

        cancelThenResellFirstSeat(attempt);
        assertThat(attemptStatus(attempt.id())).isEqualTo("INITIATED");
        messages.drain();

        assertThat(attemptStatus(attempt.id())).isEqualTo("CANCELLED");
        assertThat(psp.calls("cancel", attempt.id().toString())).isEqualTo(1);
        assertThat(psp.calls("cancel")).isEqualTo(1);
        assertThat(refundCount()).isZero();
        assertThat(orderStatus(attempt.orderId())).isEqualTo("CANCELLED");
    }

    @Test
    void ORD_06b_odeme_beklerken_iptal_para_cekilmis() {
        var attempt = testData.orderWithOpenAttempt();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());

        UUID newHoldId = cancelThenResellFirstSeat(attempt);
        messages.drain();

        assertThat(psp.calls("cancel", attempt.id().toString())).isEqualTo(1);
        assertThat(attemptStatus(attempt.id())).isEqualTo("CAPTURED");
        assertThat(refundCount()).isEqualTo(1);
        var requested = singleRefundForOrder(attempt.orderId());
        assertThat(requested.attemptId()).isEqualTo(attempt.id());
        assertThat(requested.reason()).isEqualTo("LATE_PAYMENT");
        assertThat(requested.amountMinor()).isEqualTo(20_000L);

        jobs.run("RefundJob");

        assertThat(refundCount()).isEqualTo(1);
        assertThat(singleRefundForOrder(attempt.orderId()).status()).isEqualTo("SUCCEEDED");
        assertThat(psp.refundedMinor()).isEqualTo(20_000L);
        assertThat(orderStatus(attempt.orderId())).isEqualTo("CANCELLED");
        assertThat(orderCloseReason(attempt.orderId())).isEqualTo("USER_CANCELLED");
        assertFirstSeatHeldBy(attempt, newHoldId);
    }

    @Test
    void ORD_10_iptal_edilen_koltuk_yeniden_satilir() {
        var event = testData.standardEvent();
        var u1 = testData.u1();
        var u2 = testData.u2();
        long seat = event.seatId(1);
        var firstSale = testData.paidOrder(testData.pendingOrder(testData.activeHold(event, u1, List.of(seat))));

        assertThat(cancelOrder(u1.id(), firstSale.orderId(), "PAID").status()).isEqualTo(200);
        UUID secondOrderId = buySeat(u2.id(), event.id(), seat);
        messages.drain();
        jobs.run("RefundJob");

        assertThat(ticketStatuses(seat)).containsExactlyInAnyOrder(
                firstSale.orderId() + " VOID",
                secondOrderId + " VALID");
        assertThat(orderStatus(firstSale.orderId())).isEqualTo("REFUNDED");
        assertThat(orderStatus(secondOrderId)).isEqualTo("PAID");
        assertThat(seatStatus(seat)).isEqualTo("SOLD");
        assertThat(psp.capturedMinor()).isEqualTo(2 * 10_000L);
        assertThat(psp.refundedMinor()).isEqualTo(10_000L);
        assertThat(psp.calls("refunds")).isEqualTo(1);
        assertThat(psp.calls("refunds", firstSale.attemptId().toString())).isEqualTo(1);
    }

    private UUID cancelThenResellFirstSeat(AttemptFixture attempt) {
        var cancelled = cancelOrder(attempt.userId(), attempt.orderId(), "PENDING_PAYMENT");
        assertThat(cancelled.status()).isEqualTo(200);
        assertThat(cancelled.json().get("status").asString()).isEqualTo("CANCELLED");
        assertThat(orderCloseReason(attempt.orderId())).isEqualTo("USER_CANCELLED");

        var newHold = requestHold(testData.u2().id(), attempt.eventId(), List.of(firstSeat(attempt)));
        assertThat(newHold.status()).isEqualTo(201);
        assertThat(unpublishedCount("order.closed", attempt.orderId())).isEqualTo(1);
        return uuidField(newHold, "holdId");
    }

    private void assertFirstSeatHeldBy(AttemptFixture attempt, UUID holdId) {
        assertThat(holdStatus(holdId)).isEqualTo("ACTIVE");
        assertThat(seatStatus(firstSeat(attempt))).isEqualTo("HELD");
        assertThat(seatHoldId(firstSeat(attempt))).isEqualTo(holdId);
    }

    private static long firstSeat(AttemptFixture attempt) {
        return attempt.order().hold().seatIds().getFirst();
    }

    private UUID buySeat(UUID userId, UUID eventId, long seatId) {
        var hold = requestHold(userId, eventId, List.of(seatId));
        assertThat(hold.status()).isEqualTo(201);
        var order = requestOrder(userId, uuidField(hold, "holdId"));
        assertThat(order.status()).isEqualTo(201);
        UUID orderId = uuidField(order, "orderId");
        var payment = postPayment(userId, orderId, "resale-key-1", "tok_ok");
        assertThat(payment.status()).isEqualTo(201);
        assertThat(payment.json().get("orderStatus").asString()).isEqualTo("PAID");
        return orderId;
    }

    private List<String> ticketStatuses(long seatId) {
        return jdbc.sql("SELECT order_id || ' ' || status FROM ticket WHERE event_seat_id = :id")
                .param("id", seatId).query(String.class).list();
    }
}
