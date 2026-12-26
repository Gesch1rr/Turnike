package com.bilet.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.e2e.PspLedger.Cash;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

abstract class SeatReturnScenarios extends E2eScenarios {

    @Test
    void E2E_05_terk_edilen_koltuk_baskasina_satilir() {
        SeatedEvent event = admin.openEvent(Duration.ofDays(30));
        Customer abandoning = Customer.signUp();
        Customer nonPaying = Customer.signUp();
        Customer buyer = Customer.signUp();
        UUID abandonedHold = abandoning.holdSeats(event, 1);
        UUID unpaidOrder = nonPaying.openOrder(event, 2);

        awaitAvailable(buyer, event, 1, Duration.ofSeconds(25));
        awaitAvailable(buyer, event, 2, Duration.ofSeconds(5));
        UUID boughtOrder = buyer.buy(event, "tok_ok", 1, 2);

        assertAnswer(abandoning.order(abandonedHold), "409 HOLD_EXPIRED");
        assertAnswer(nonPaying.pay(unpaidOrder, "tok_ok"), "409 ORDER_CLOSED");
        audit.assertSettled();
        assertThat(database.orderStatus(boughtOrder)).isEqualTo("PAID");
        assertThat(database.holdStatus(abandonedHold)).isEqualTo("EXPIRED");
        assertThat(database.orderStatus(unpaidOrder)).isEqualTo("EXPIRED");
        assertThat(database.closeReason(unpaidOrder)).isEqualTo("DEADLINE");
        assertThat(database.texts("SELECT order_id || ' ' || status FROM ticket WHERE event_id = ?", event.id()))
                .containsExactly(boughtOrder + " VALID", boughtOrder + " VALID");
    }

    @Test
    void E2E_06_iptal_edilen_siparisin_koltugu_yeniden_satilir() {
        SeatedEvent event = admin.openEvent(Duration.ofDays(30));
        Customer cancelling = Customer.signUp();
        Customer nextBuyer = Customer.signUp();
        Cash before = psp.balance();
        UUID cancelledOrder = cancelling.buy(event, "tok_refund_flaky", 1);
        awaitTicketMail(cancelling);

        assertAnswer(cancelling.cancel(cancelledOrder, "PAID"), "200");
        assertAnswer(cancelling.cancel(cancelledOrder, "PAID"), "200");
        UUID newOrder = nextBuyer.buy(event, "tok_ok", 1);

        awaitRefund(cancelledOrder, "USER_CANCELLED SUCCEEDED", WAIT_LIMIT);
        within(WAIT_LIMIT).untilAsserted(() -> assertThat(mailbox.refundMails(cancelling)).hasSize(1));
        audit.assertSettled();
        assertThat(database.number("SELECT try_count FROM refund WHERE order_id = ?", cancelledOrder)).isEqualTo(4);
        assertThat(database.orderStatus(cancelledOrder)).isEqualTo("REFUNDED");
        assertThat(cancelling.ticketValues(cancelledOrder, "status")).containsExactly("VOID");
        assertThat(nextBuyer.ticketValues(newOrder, "status")).containsExactly("VALID");
        assertThat(mailbox.ticketMails(cancelling)).hasSize(1);
        assertThat(mailbox.refundMails(cancelling)).hasSize(1);
        assertThat(psp.balance().since(before))
                .isEqualTo(new Cash(2 * SeatedEvent.SEAT_PRICE, SeatedEvent.SEAT_PRICE));
    }

    private static void awaitAvailable(Customer customer, SeatedEvent event, int seatNumber, Duration limit) {
        long seatId = event.seats(seatNumber).getFirst();
        within(limit).pollInterval(Duration.ofSeconds(1)).until(() -> customer.seesAvailable(event, seatId));
    }
}
