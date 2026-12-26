package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.TestFixtures.AttemptFixture;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("db")
class PaymentEventCancelDbIT extends PaymentOrderFlowSupport {

    @Test
    void ORD_12a_etkinlik_iptalinde_odeme_bekleyen_siparis() {
        var attempt = capturedWithoutReply();

        assertThat(cancelEvent(testData.admin("admin@test.local").id(), attempt.eventId()).status()).isEqualTo(200);
        messages.drain();
        assertClosedByEventCancel(attempt);
        assertThat(seatStatuses(attempt.order().hold().seatIds())).containsOnly("AVAILABLE");
        assertThat(attemptStatus(attempt.id())).isEqualTo("INITIATED");

        messages.drain();
        assertThat(psp.calls("cancel", attempt.id().toString())).isEqualTo(1);
        assertThat(attemptStatus(attempt.id())).isEqualTo("CAPTURED");
        assertSingleEventCancelRefund(attempt, "REQUESTED");

        jobs.run("RefundJob");
        assertSingleEventCancelRefund(attempt, "SUCCEEDED");
        assertThat(psp.refundedMinor()).isEqualTo(psp.capturedMinor()).isEqualTo(20_000L);
        assertThat(ticketCount(attempt.orderId())).isZero();
        assertClosedByEventCancel(attempt);
    }

    @Test
    void CAT_06b_tahsilat_iptal_tuketicisinden_once_gelir() {
        var attempt = capturedWithoutReply();
        assertThat(cancelEvent(testData.admin("admin@test.local").id(), attempt.eventId()).status()).isEqualTo(200);
        assertThat(unpublishedCount("event.cancelled", attempt.eventId())).isEqualTo(1);

        var webhook = psp.webhook("payment.captured", attempt.id().toString(),
                "psp_" + attempt.id(), attempt.amountMinor());

        assertThat(webhook.status()).isEqualTo(200);
        assertRefundedWithoutSale(attempt);

        messages.drain();
        assertThat(unpublishedCount("event.cancelled", attempt.eventId())).isZero();
        assertRefundedWithoutSale(attempt);
    }

    private AttemptFixture capturedWithoutReply() {
        var attempt = testData.orderWithOpenAttempt();
        psp.seedCaptured(attempt.id().toString(), "psp_" + attempt.id(), attempt.amountMinor());
        return attempt;
    }

    private void assertRefundedWithoutSale(AttemptFixture attempt) {
        assertClosedByEventCancel(attempt);
        assertThat(attemptStatus(attempt.id())).isEqualTo("CAPTURED");
        assertSingleEventCancelRefund(attempt, "REQUESTED");
        assertThat(ticketCount(attempt.orderId())).isZero();
        assertThat(outboxCount("order.paid", attempt.orderId())).isZero();
    }

    private void assertClosedByEventCancel(AttemptFixture attempt) {
        assertThat(orderStatus(attempt.orderId())).isEqualTo("CANCELLED");
        assertThat(orderCloseReason(attempt.orderId())).isEqualTo("EVENT_CANCELLED");
    }

    private void assertSingleEventCancelRefund(AttemptFixture attempt, String status) {
        assertThat(refundCount()).isEqualTo(1);
        var refund = singleRefundForOrder(attempt.orderId());
        assertThat(refund.attemptId()).isEqualTo(attempt.id());
        assertThat(refund.reason()).isEqualTo("EVENT_CANCELLED");
        assertThat(refund.amountMinor()).isEqualTo(20_000L);
        assertThat(refund.status()).isEqualTo(status);
    }
}
