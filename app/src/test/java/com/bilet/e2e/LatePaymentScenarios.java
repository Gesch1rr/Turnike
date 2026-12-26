package com.bilet.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

abstract class LatePaymentScenarios extends E2eScenarios {

    private static final String CLOSED_AFTER_DEADLINE_SECONDS =
            "SELECT floor(extract(epoch FROM updated_at - payment_deadline))::bigint FROM orders WHERE id = ?";

    @Test
    @Tag("ORD-06c")
    void E2E_09_odeme_surerken_vazgecen_kullanici() {
        SeatedEvent event = admin.openEvent(Duration.ofDays(30));
        Customer cancelling = Customer.signUp();
        Customer nextBuyer = Customer.signUp();
        UUID cancelledOrder = cancelling.openOrder(event, 1, 2);

        assertPayment(cancelling.pay(cancelledOrder, "tok_late_ok"), "202", "PENDING", "PENDING_PAYMENT");
        assertAnswer(cancelling.cancel(cancelledOrder, "PENDING_PAYMENT"), "200");
        UUID newOrder = nextBuyer.buy(event, "tok_ok", 1, 2);

        awaitLateRefund(cancelling, cancelledOrder);
        audit.assertSettled();
        assertThat(database.orderStatus(cancelledOrder)).isEqualTo("CANCELLED");
        assertThat(database.orderStatus(newOrder)).isEqualTo("PAID");
        assertThat(nextBuyer.ticketValues(newOrder, "status")).containsExactly("VALID", "VALID");
    }

    @Test
    void E2E_10_sure_dolduktan_sonra_gelen_para() {
        SeatedEvent event = admin.openEvent(Duration.ofDays(30));
        Customer late = Customer.signUp();
        Customer nextBuyer = Customer.signUp();
        UUID expiredOrder = late.openOrder(event, 1, 2);

        assertPayment(late.pay(expiredOrder, "tok_late_ok"), "202", "PENDING", "PENDING_PAYMENT");
        awaitOrderStatus(expiredOrder, "EXPIRED", LATE_CAPTURE_LIMIT);
        assertThat(database.number(CLOSED_AFTER_DEADLINE_SECONDS, expiredOrder)).isGreaterThanOrEqualTo(10);
        UUID newOrder = nextBuyer.buy(event, "tok_ok", 1, 2);

        awaitLateRefund(late, expiredOrder);
        audit.assertSettled();
        assertThat(database.orderStatus(expiredOrder)).isEqualTo("EXPIRED");
        assertThat(database.orderStatus(newOrder)).isEqualTo("PAID");
    }

    private void awaitLateRefund(Customer customer, UUID orderId) {
        awaitRefund(orderId, "LATE_PAYMENT SUCCEEDED", LATE_CAPTURE_LIMIT);
        within(WAIT_LIMIT).untilAsserted(() -> assertThat(mailbox.refundMails(customer)).hasSize(1));
    }
}
