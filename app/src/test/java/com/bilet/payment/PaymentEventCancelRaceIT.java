package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.RaceDelay;
import com.bilet.support.RaceRunner;
import com.bilet.support.TestFixtures.OrderFixture;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("yaris")
class PaymentEventCancelRaceIT extends PaymentOrderFlowSupport {

    private static final Set<String> PAYMENT_RESULTS =
            Set.of("PAY 201", "PAY 409 EVENT_NOT_ON_SALE", "PAY 409 ORDER_CLOSED");

    private record Tour(OrderFixture order, String context) {}

    @BeforeEach
    void keepConfirmTransactionOpenLonger() {
        jdbcTemplate.execute("CREATE FUNCTION slow_confirm() RETURNS trigger AS $$ BEGIN "
                + "IF current_query() LIKE '%CONSUMED%' THEN PERFORM pg_sleep(0.02); END IF; "
                + "RETURN NULL; END; $$ LANGUAGE plpgsql");
        jdbcTemplate.execute("CREATE TRIGGER slow_confirm BEFORE UPDATE ON seat_hold "
                + "FOR EACH STATEMENT EXECUTE FUNCTION slow_confirm()");
    }

    @AfterEach
    void removeConfirmDelay() {
        jdbcTemplate.execute("DROP FUNCTION IF EXISTS slow_confirm() CASCADE");
    }

    @Test
    void CAT_06a_etkinlik_iptali_ile_odeme_onayi_ayni_anda() throws Exception {
        int tourCount = 150 * raceScale();
        UUID adminId = testData.admin("admin@test.local").id();
        var delays = RaceDelays.seeded("CAT-06a");
        List<Tour> tours = new ArrayList<>(tourCount);
        for (int no = 0; no < tourCount; no++) {
            tours.add(racePaymentAgainstEventCancel(no, adminId, delays));
        }
        messages.drain();
        jobs.run("RefundJob");
        messages.drain();

        Map<String, Integer> finalStatuses = new TreeMap<>();
        for (Tour tour : tours) {
            assertMoneyReturnedAndSeatsFree(tour);
            finalStatuses.merge(orderStatus(tour.order().id()), 1, Integer::sum);
        }
        assertThat(finalStatuses).as("seed=%d", delays.seed()).containsOnlyKeys("CANCELLED", "REFUNDED");
        assertThat(psp.capturedMinor()).isPositive().isEqualTo(psp.refundedMinor());
        assertThat(metrics.delta("job.failed", "job", "EventCancelledConsumer")).as("seed=%d", delays.seed()).isZero();
        assertThat(metrics.delta("invariant.violation")).as("seed=%d", delays.seed()).isZero();
    }

    private Tour racePaymentAgainstEventCancel(int no, UUID adminId, RaceDelays delays) throws Exception {
        var order = testData.pendingOrder();
        RaceDelay delay = delays.next(no);

        var counts = RaceRunner.race(2, worker -> {
            if (worker == 0) {
                delay.beforeFirst();
                return "PAY " + postPayment(order.userId(), order.id(), "event-race-key", "tok_ok").summary();
            }
            delay.beforeSecond();
            String cancelled = cancelEvent(adminId, order.eventId()).summary();
            messages.drain();
            return "EVENT " + cancelled;
        });

        String context = "seed=%d tour=%d counts=%s".formatted(delays.seed(), no, counts);
        assertThat(counts).as(context).hasSize(2).containsEntry("EVENT 200", 1);
        assertThat(counts.keySet()).as(context).containsAnyElementsOf(PAYMENT_RESULTS);
        return new Tour(order, context);
    }

    private void assertMoneyReturnedAndSeatsFree(Tour tour) {
        var orderId = tour.order().id();
        String status = orderStatus(orderId);
        assertThat(status).as(tour.context()).isIn("CANCELLED", "REFUNDED");
        assertThat(orderCloseReason(orderId)).as(tour.context()).isEqualTo("EVENT_CANCELLED");
        assertThat(seatStatuses(tour.order().hold().seatIds())).as(tour.context()).containsOnly("AVAILABLE");
        assertThat(validTicketCount(orderId)).as(tour.context()).isZero();

        int captured = capturedAttemptCount(orderId);
        assertThat(refundCount(orderId)).as(tour.context()).isEqualTo(captured);
        if (captured == 0) {
            assertThat(status).as(tour.context()).isEqualTo("CANCELLED");
            return;
        }
        var refund = singleRefundForOrder(orderId);
        assertThat(refund.reason()).as(tour.context()).isEqualTo("EVENT_CANCELLED");
        assertThat(refund.amountMinor()).as(tour.context()).isEqualTo(20_000L);
        assertThat(refund.status()).as(tour.context()).isEqualTo("SUCCEEDED");
    }
}
