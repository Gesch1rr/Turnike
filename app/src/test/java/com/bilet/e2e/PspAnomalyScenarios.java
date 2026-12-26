package com.bilet.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.e2e.PspLedger.Cash;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

abstract class PspAnomalyScenarios extends E2eScenarios {

    @Test
    void E2E_11_tekrarli_ve_sirasiz_webhook() {
        SeatedEvent event = admin.openEvent(Duration.ofDays(30));
        Customer repeated = Customer.signUp();
        Customer outOfOrder = Customer.signUp();
        UUID repeatedOrder = repeated.buy(event, "tok_dup_webhook", 1, 2);
        UUID outOfOrderOrder = outOfOrder.buy(event, "tok_out_of_order", 3, 4);

        awaitWebhooks(repeatedOrder, "payment.captured", "payment.captured");
        awaitWebhooks(outOfOrderOrder, "payment.captured", "payment.pending");
        awaitTicketMail(repeated);
        awaitTicketMail(outOfOrder);
        audit.assertSettled();
        assertPaidOnce(repeated, repeatedOrder);
        assertPaidOnce(outOfOrder, outOfOrderOrder);
    }

    @Test
    void E2E_12_eksik_tahsilat_ardindan_dogru_odeme() {
        SeatedEvent event = admin.openEvent(Duration.ofDays(30));
        Customer buyer = Customer.signUp();
        UUID orderId = buyer.openOrder(event, 1, 2);
        Cash before = psp.balance();

        assertPayment(buyer.pay(orderId, "tok_wrong_amount"), "201", "CAPTURED", "PENDING_PAYMENT");
        assertPayment(buyer.pay(orderId, "tok_ok"), "201", "CAPTURED", "PAID");

        awaitRefund(orderId, "AMOUNT_MISMATCH SUCCEEDED", WAIT_LIMIT);
        audit.assertSettled();
        assertThat(database.number("SELECT amount_minor FROM refund WHERE order_id = ?", orderId)).isEqualTo(19_900);
        assertThat(database.orderStatus(orderId)).isEqualTo("PAID");
        assertThat(psp.balance().since(before)).isEqualTo(new Cash(39_900, 19_900));
    }

    private void awaitWebhooks(UUID orderId, String... types) {
        UUID attemptId = database.attemptIds(orderId).getFirst();
        within(WAIT_LIMIT).untilAsserted(() ->
                assertThat(database.webhookTypes(attemptId)).containsExactly(types));
    }

    private void assertPaidOnce(Customer customer, UUID orderId) {
        assertThat(database.orderStatus(orderId)).isEqualTo("PAID");
        assertThat(database.attemptStatuses(orderId)).containsExactly("CAPTURED");
        assertThat(database.refunds(orderId)).isEmpty();
        assertThat(customer.ticketValues(orderId, "status")).containsExactly("VALID", "VALID");
        assertThat(mailbox.ticketMails(customer)).hasSize(1);
    }
}
