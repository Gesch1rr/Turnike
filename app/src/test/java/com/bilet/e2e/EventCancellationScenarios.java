package com.bilet.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient.ApiResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

abstract class EventCancellationScenarios extends E2eScenarios {

    private static final String MOVE_START_CLOSER = """
            UPDATE event
            SET starts_at = now() + interval '2 hours', sales_close_at = now() + interval '1 hour'
            WHERE id = ?
            """;

    @Test
    void E2E_07_her_durumda_siparis_varken_etkinlik_iptali() {
        SeatedEvent event = admin.openEvent(Duration.ofHours(48));
        List<Customer> customers = Stream.generate(Customer::signUp).limit(9).toList();
        UUID expiredOrder = customers.get(8).openOrder(event, 9);
        awaitOrderStatus(expiredOrder, "EXPIRED", WAIT_LIMIT);

        UUID hold = customers.get(0).holdSeats(event, 1);
        UUID unpaidOrder = customers.get(1).openOrder(event, 2);
        UUID asyncOrder = customers.get(2).openOrder(event, 3);
        UUID timedOutOrder = customers.get(3).openOrder(event, 4);
        UUID paidOrder = customers.get(4).buy(event, "tok_ok", 5);
        UUID usedOrder = customers.get(5).buy(event, "tok_ok", 6);
        UUID refundedOrder = customers.get(6).buy(event, "tok_refund_flaky", 7);
        assertAnswer(customers.get(6).cancel(refundedOrder, "PAID"), "200");
        UUID cancelledOrder = customers.get(7).openOrder(event, 8);
        assertAnswer(customers.get(7).cancel(cancelledOrder, "PENDING_PAYMENT"), "200");
        database.jdbc().sql(MOVE_START_CLOSER).param(event.id()).update();
        String usedCode = customers.get(5).ticketValues(usedOrder, "code").getFirst();
        assertAnswer(admin.checkIn(event, usedCode), "200");

        payTogether(customers.get(2), asyncOrder, customers.get(3), timedOutOrder);
        assertAnswer(admin.cancelEvent(event), "200");

        audit.assertSettled();
        assertThat(database.holdStatus(hold)).isEqualTo("EXPIRED");
        assertClosed(unpaidOrder, "CANCELLED", "EVENT_CANCELLED");
        assertThat(database.refunds(unpaidOrder)).isEmpty();
        assertRefundedOnlyWhenCaptured(asyncOrder);
        assertRefundedOnlyWhenCaptured(timedOutOrder);
        assertRefunded(paidOrder, "EVENT_CANCELLED SUCCEEDED");
        assertRefunded(usedOrder, "EVENT_CANCELLED SUCCEEDED");
        assertRefunded(refundedOrder, "USER_CANCELLED SUCCEEDED");
        assertThat(database.number(
                "SELECT count(*) FROM ticket WHERE order_id = ? AND used_at IS NOT NULL", usedOrder)).isEqualTo(1);
        assertClosed(cancelledOrder, "CANCELLED", "USER_CANCELLED");
        assertClosed(expiredOrder, "EXPIRED", "DEADLINE");
        assertThat(database.seatCount(event, "AVAILABLE")).isEqualTo(SeatedEvent.SEAT_COUNT);
        assertAnswer(Customer.signUp().hold(event, 1), "409 EVENT_NOT_ON_SALE");
    }

    private static void payTogether(Customer first, UUID firstOrder, Customer second, UUID secondOrder) {
        CompletableFuture<ApiResponse> async =
                CompletableFuture.supplyAsync(() -> first.pay(firstOrder, "tok_async_ok"));
        CompletableFuture<ApiResponse> timedOut =
                CompletableFuture.supplyAsync(() -> second.pay(secondOrder, "tok_timeout_ok"));
        assertAnswer(async.join(), "202");
        assertAnswer(timedOut.join(), "202");
    }

    private void assertClosed(UUID orderId, String status, String closeReason) {
        assertThat(database.orderStatus(orderId)).isEqualTo(status);
        assertThat(database.closeReason(orderId)).isEqualTo(closeReason);
    }

    private void assertRefunded(UUID orderId, String refund) {
        assertThat(database.orderStatus(orderId)).isEqualTo("REFUNDED");
        assertThat(database.refunds(orderId)).containsExactly(refund);
        assertThat(database.texts("SELECT status FROM ticket WHERE order_id = ?", orderId)).containsExactly("VOID");
    }

    private void assertRefundedOnlyWhenCaptured(UUID orderId) {
        boolean captured = database.attemptStatuses(orderId).equals(List.of("CAPTURED"));
        assertThat(database.orderStatus(orderId)).isIn("CANCELLED", "REFUNDED");
        assertThat(database.refunds(orderId))
                .isEqualTo(captured ? List.of("EVENT_CANCELLED SUCCEEDED") : List.of());
    }
}
