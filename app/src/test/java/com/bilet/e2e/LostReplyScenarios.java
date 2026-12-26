package com.bilet.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.e2e.PspLedger.Cash;
import com.bilet.support.ApiClient.ApiResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

abstract class LostReplyScenarios extends E2eScenarios {

    private static final Duration RECOVERY_LIMIT = Duration.ofSeconds(10);

    @Test
    @Tag("PAY-04c")
    void E2E_03_cevap_kayboldu_para_cekildi() {
        SeatedEvent event = admin.openEvent(Duration.ofDays(30));
        Customer buyer = Customer.signUp();
        UUID orderId = buyer.openOrder(event, 1, 2);
        String key = UUID.randomUUID().toString();
        Cash before = psp.balance();

        ApiResponse unanswered = buyer.pay(orderId, "tok_timeout_ok", key);
        assertPayment(unanswered, "202", "INITIATED", "PENDING_PAYMENT");
        within(RECOVERY_LIMIT).until(() -> buyer.orderStatus(orderId).equals("PAID"));

        ApiResponse repeated = buyer.pay(orderId, "tok_timeout_ok", key);
        assertPayment(repeated, "201", "CAPTURED", "PAID");
        assertThat(repeated.json().get("attemptId")).isEqualTo(unanswered.json().get("attemptId"));

        awaitTicketMail(buyer);
        audit.assertSettled();
        assertThat(psp.balance().since(before)).isEqualTo(new Cash(2 * SeatedEvent.SEAT_PRICE, 0));
        assertThat(buyer.ticketValues(orderId, "status")).containsExactly("VALID", "VALID");
        assertThat(mailbox.ticketMails(buyer)).hasSize(1);
    }

    @Test
    void E2E_04_odeme_istegi_pspye_ulasmadi() {
        SeatedEvent event = admin.openEvent(Duration.ofDays(30));
        Customer buyer = Customer.signUp();
        UUID orderId = buyer.openOrder(event, 1, 2);
        Cash before = psp.balance();

        assertPayment(buyer.pay(orderId, "tok_timeout_lost"), "202", "INITIATED", "PENDING_PAYMENT");
        List<String> answers = retryUntilAccepted(buyer, orderId);

        assertThat(answers).hasSizeGreaterThan(1).last().isEqualTo("201");
        assertThat(answers.subList(0, answers.size() - 1)).containsOnly("409 PAYMENT_IN_PROGRESS");
        audit.assertSettled();
        assertThat(database.attemptStatuses(orderId)).containsExactly("CANCELLED", "CAPTURED");
        assertThat(database.orderStatus(orderId)).isEqualTo("PAID");
        assertThat(psp.balance().since(before)).isEqualTo(new Cash(2 * SeatedEvent.SEAT_PRICE, 0));
    }

    private static List<String> retryUntilAccepted(Customer buyer, UUID orderId) {
        List<String> answers = new ArrayList<>();
        within(RECOVERY_LIMIT).pollDelay(Duration.ZERO).pollInterval(Duration.ofSeconds(1)).until(() -> {
            answers.add(buyer.pay(orderId, "tok_ok").summary());
            return !answers.getLast().startsWith("409");
        });
        return answers;
    }
}
