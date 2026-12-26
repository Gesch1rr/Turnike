package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.RaceDelay;
import com.bilet.support.RaceRunner;
import com.bilet.support.TestFixtures.OrderFixture;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("yaris")
class PaymentHoldLimitRaceIT extends PaymentOrderFlowSupport {

    private static final String BEFORE_CONFIRM = "HOLD 409 ACTIVE_HOLD_EXISTS";
    private static final String AFTER_CONFIRM = "HOLD 409 SEAT_LIMIT_EXCEEDED";

    @Test
    void INV_07a_dort_koltuk_onaylanirken_uc_koltuk_daha() throws Exception {
        int tours = 150 * raceScale();
        var users = testData.users(tours);
        var delays = RaceDelays.seeded("INV-07a");
        Map<String, Integer> totals = new TreeMap<>();

        for (int tour = 0; tour < tours; tour++) {
            var event = testData.standardEvent();
            var order = testData.pendingOrder(testData.activeHold(event, users.get(tour), event.seatIds().subList(0, 4)));

            Map<String, Integer> counts = racePaymentAgainstHold(order, delays.next(tour));

            String context = "seed=%d tour=%d counts=%s".formatted(delays.seed(), tour, counts);
            assertThat(counts).as(context).hasSize(2).containsEntry("PAY 201", 1);
            assertThat(counts.keySet()).as(context).containsAnyOf(BEFORE_CONFIRM, AFTER_CONFIRM);
            assertThat(orderStatus(order.id())).as(context).isEqualTo("PAID");
            assertThat(seatsOwnedBy(order)).as(context).containsExactly("SOLD", "SOLD", "SOLD", "SOLD");
            counts.forEach((result, count) -> totals.merge(result, count, Integer::sum));
        }

        assertThat(totals).as("seed=%d", delays.seed()).containsKeys(BEFORE_CONFIRM, AFTER_CONFIRM);
    }

    private Map<String, Integer> racePaymentAgainstHold(OrderFixture order, RaceDelay delay) throws Exception {
        var event = order.hold().event();
        List<Long> extraSeats = event.seatIds().subList(6, 9);
        return RaceRunner.race(2, worker -> {
            if (worker == 0) {
                delay.beforeFirst();
                return "PAY " + postPayment(order.userId(), order.id(), "limit-key-1", "tok_ok").summary();
            }
            delay.beforeSecond();
            return "HOLD " + requestHold(order.userId(), event.id(), extraSeats).summary();
        });
    }

    private List<String> seatsOwnedBy(OrderFixture order) {
        return jdbc.sql("SELECT status FROM event_seat WHERE event_id = :event AND owner_user_id = :user")
                .param("event", order.eventId()).param("user", order.userId()).query(String.class).list();
    }
}
