package com.bilet.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient.ApiResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

abstract class RefundReviewScenarios extends E2eScenarios {

    private static final int TRY_LIMIT = 6;

    @Test
    void E2E_13_iade_hic_gecmiyor_admin_devreye_giriyor() {
        SeatedEvent event = admin.openEvent(Duration.ofDays(30));
        Customer buyer = Customer.signUp();
        UUID orderId = buyer.buy(event, "tok_refund_dead", 1, 2);
        awaitTicketMail(buyer);
        assertAnswer(buyer.cancel(orderId, "PAID"), "200");

        JsonNode refund = awaitManualReview(orderId);
        ApiResponse retried = admin.retryRefund(refund.get("refundId").asString());
        assertAnswer(retried, "202");
        assertThat(retried.json().get("status").asString()).isEqualTo("REQUESTED");
        assertThat(database.refunds(orderId)).containsExactly("USER_CANCELLED REQUESTED");

        awaitManualReview(orderId);
        assertThat(database.orderStatus(orderId)).isEqualTo("REFUND_PENDING");
        audit.assertConsistentWithCashGap(2 * SeatedEvent.SEAT_PRICE);
    }

    private JsonNode awaitManualReview(UUID orderId) {
        awaitRefund(orderId, "USER_CANCELLED MANUAL_REVIEW", WAIT_LIMIT);
        JsonNode refund = admin.refundsInManualReview().json().get("items").valueStream()
                .filter(item -> item.get("orderId").asString().equals(orderId.toString()))
                .findFirst().orElseThrow();
        assertThat(refund.get("tryCount").asInt()).isEqualTo(TRY_LIMIT);
        assertThat(refund.get("lastError").asString()).isNotBlank();
        return refund;
    }
}
