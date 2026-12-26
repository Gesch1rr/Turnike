package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient.ApiResponse;
import com.bilet.support.RaceDelay;
import com.bilet.support.RaceRunner;
import com.bilet.support.TestFixtures.OrderFixture;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("yaris")
class PaymentOrderCancelRaceIT extends PaymentOrderFlowSupport {

    private record Tour(OrderFixture order, ApiResponse payment, ApiResponse cancel, String context) {

        boolean cancelWon() {
            return cancel.status() == 200;
        }
    }

    @Test
    void ORD_07a_iptal_ile_odeme_onayi_ayni_anda() throws Exception {
        int tourCount = 150 * raceScale();
        var delays = RaceDelays.seeded("ORD-07a");
        List<Tour> tours = new ArrayList<>(tourCount);
        for (int no = 0; no < tourCount; no++) {
            tours.add(racePaymentAgainstCancel(no, delays));
        }
        messages.drain();
        jobs.run("RefundJob");

        for (Tour tour : tours) {
            if (tour.cancelWon()) {
                assertCancelledAndMoneyReturned(tour);
            } else {
                assertPaidAndCancelRejected(tour);
            }
        }
        assertThat(tours).as("seed=%d", delays.seed())
                .anyMatch(Tour::cancelWon)
                .anyMatch(tour -> !tour.cancelWon());
        long paidOrders = tours.stream().filter(tour -> !tour.cancelWon()).count();
        assertThat(psp.capturedMinor() - psp.refundedMinor()).isEqualTo(paidOrders * 20_000L);
    }

    private Tour racePaymentAgainstCancel(int no, RaceDelays delays) throws Exception {
        var order = testData.pendingOrder();
        RaceDelay delay = delays.next(no);
        var payment = new AtomicReference<ApiResponse>();
        var cancel = new AtomicReference<ApiResponse>();

        var counts = RaceRunner.race(2, worker -> {
            if (worker == 0) {
                delay.beforeFirst();
                payment.set(postPayment(order.userId(), order.id(), "cancel-race-key", "tok_ok"));
                return "PAY " + payment.get().summary();
            }
            delay.beforeSecond();
            cancel.set(cancelOrder(order.userId(), order.id(), "PENDING_PAYMENT"));
            return "CANCEL " + cancel.get().summary();
        });

        String context = "seed=%d tour=%d counts=%s".formatted(delays.seed(), no, counts);
        assertThat(payment.get()).as(context).isNotNull();
        assertThat(cancel.get()).as(context).isNotNull();
        return new Tour(order, payment.get(), cancel.get(), context);
    }

    private void assertCancelledAndMoneyReturned(Tour tour) {
        var orderId = tour.order().id();
        assertThat(orderStatus(orderId)).as(tour.context()).isEqualTo("CANCELLED");
        assertThat(ticketCount(orderId)).as(tour.context()).isZero();
        if ("409 ORDER_CLOSED".equals(tour.payment().summary())) {
            assertThat(attemptCount(orderId)).as(tour.context()).isZero();
            assertThat(refundCount(orderId)).as(tour.context()).isZero();
            return;
        }
        assertThat(tour.payment().summary()).as(tour.context()).isEqualTo("201");
        assertThat(refundCount(orderId)).as(tour.context()).isEqualTo(1);
        var refund = singleRefundForOrder(orderId);
        assertThat(refund.reason()).as(tour.context()).isEqualTo("LATE_PAYMENT");
        assertThat(refund.amountMinor()).as(tour.context()).isEqualTo(20_000L);
        assertThat(refund.status()).as(tour.context()).isEqualTo("SUCCEEDED");
    }

    private void assertPaidAndCancelRejected(Tour tour) {
        var orderId = tour.order().id();
        assertThat(tour.cancel().summary()).as(tour.context()).isEqualTo("409 ORDER_STATE_CHANGED");
        assertThat(tour.cancel().json().get("orderStatus").asString()).as(tour.context()).isEqualTo("PAID");
        assertThat(tour.payment().summary()).as(tour.context()).isEqualTo("201");
        assertThat(orderStatus(orderId)).as(tour.context()).isEqualTo("PAID");
        assertThat(validTicketCount(orderId)).as(tour.context()).isEqualTo(2);
        assertThat(refundCount(orderId)).as(tour.context()).isZero();
    }
}
