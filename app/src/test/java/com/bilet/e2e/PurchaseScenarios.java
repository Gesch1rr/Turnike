package com.bilet.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.e2e.PspLedger.Cash;
import com.bilet.support.ApiClient.ApiResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

abstract class PurchaseScenarios extends E2eScenarios {

    @Test
    void E2E_01_kayittan_kapida_okutmaya() {
        SeatedEvent event = admin.openEvent(Duration.ofHours(2));
        Customer buyer = Customer.signUp();
        assertThat(buyer.listEvents().json().get("items").findValuesAsString("id")).contains(event.id().toString());
        assertAnswer(buyer.seatMap(event), "200");

        UUID holdId = buyer.holdSeats(event, 1, 2);
        ApiResponse opened = buyer.order(holdId);
        assertAnswer(opened, "201");
        UUID orderId = Customer.orderIdOf(opened);
        assertPayment(buyer.pay(orderId, "tok_ok"), "201", "CAPTURED", "PAID");
        assertAnswer(buyer.tickets(orderId), "200");
        List<String> codes = buyer.ticketValues(orderId, "code");
        assertThat(codes).hasSize(2);

        assertAnswer(admin.checkIn(event, codes.getFirst()), "200");
        assertAnswer(admin.checkIn(event, codes.getLast()), "200");
        assertAnswer(admin.checkIn(event, codes.getFirst()), "409 TICKET_ALREADY_USED");

        awaitTicketMail(buyer);
        UUID attemptId = database.attemptIds(orderId).getFirst();
        within(WAIT_LIMIT).until(() -> !database.webhookTypes(attemptId).isEmpty());
        audit.assertSettled();
        assertThat(mailbox.ticketMails(buyer)).singleElement().asString().contains(event.name()).contains(codes);
        assertThat(database.orderStatus(orderId)).isEqualTo("PAID");
        assertThat(database.seatCount(event, "SOLD")).isEqualTo(2);
        assertThat(database.holdStatus(holdId)).isEqualTo("CONSUMED");
        assertThat(buyer.ticketValues(orderId, "status")).containsExactly("USED", "USED");
        assertThat(database.webhookTypes(attemptId)).containsExactly("payment.captured");
    }

    @Test
    void E2E_02_reddedilen_kart_sonra_ikinci_kart() {
        SeatedEvent event = admin.openEvent(Duration.ofDays(30));
        Customer buyer = Customer.signUp();
        UUID orderId = buyer.openOrder(event, 1, 2);

        ApiResponse declined = buyer.pay(orderId, "tok_declined");
        assertPayment(declined, "201", "DECLINED", "PENDING_PAYMENT");
        assertThat(declined.json().get("declineCode").asString()).isEqualTo("insufficient_funds");
        within(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(event.seats(1, 2)).noneMatch(seatId -> buyer.seesAvailable(event, seatId)));

        assertPayment(buyer.pay(orderId, "tok_ok"), "201", "CAPTURED", "PAID");
        awaitTicketMail(buyer);
        audit.assertSettled();
        assertThat(database.attemptIds(orderId)).extracting(psp::paymentStatus)
                .containsExactly("DECLINED", "CAPTURED");
        assertThat(mailbox.ticketMails(buyer)).hasSize(1);
    }

    @Test
    @Tag("AUTH-05b")
    void E2E_08_token_satin_almanin_ortasinda_biter() {
        SeatedEvent event = admin.openEvent(Duration.ofDays(30));
        Customer buyer = Customer.signUp();
        Cash before = psp.balance();
        UUID holdId = buyer.holdSeats(event, 1, 2);

        assertAnswer(buyer.withExpiredToken().order(holdId), "401 UNAUTHENTICATED");
        assertThat(database.number("SELECT count(*) FROM orders WHERE hold_id = ?", holdId)).isZero();

        Customer returned = buyer.signInAgain();
        ApiResponse opened = returned.order(holdId);
        assertAnswer(opened, "201");
        UUID orderId = Customer.orderIdOf(opened);

        assertAnswer(returned.withExpiredToken().pay(orderId, "tok_ok"), "401 UNAUTHENTICATED");
        assertThat(database.attemptIds(orderId)).isEmpty();
        assertPayment(returned.signInAgain().pay(orderId, "tok_ok"), "201", "CAPTURED", "PAID");

        audit.assertSettled();
        assertThat(database.attemptStatuses(orderId)).containsExactly("CAPTURED");
        assertThat(psp.balance().since(before)).isEqualTo(new Cash(2 * SeatedEvent.SEAT_PRICE, 0));
    }
}
