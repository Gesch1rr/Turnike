package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient;
import com.bilet.support.RowLock;
import com.bilet.support.TestFixtures.HoldFixture;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

@Tag("yaris")
@TestPropertySource(properties = {
        "spring.datasource.hikari.connection-init-sql=SET lock_timeout = '10s'; SET statement_timeout = '15s'; SET idle_in_transaction_session_timeout = '15s'"
})
class PaymentCancelledEventRaceIT extends PaymentOrderFlowSupport {

    @Test
    void ORD_12b_iptal_tuketicisi_gectikten_sonra_yazilan_siparis() {
        var hold = testData.activeHold();
        UUID userId = hold.user().id();
        Instant deadline = clock.instant().plus(Duration.ofMinutes(10));

        var order = orderWrittenAfterEventCancel(hold);
        assertThat(order.status()).isEqualTo(201);
        UUID orderId = uuidField(order, "orderId");
        assertThat(orderStatus(orderId)).isEqualTo("PENDING_PAYMENT");

        var payment = postPayment(userId, orderId, "late-order-key", "tok_ok");
        assertThat(payment.summary()).isEqualTo("409 EVENT_NOT_ON_SALE");
        assertThat(psp.calls("payments")).isZero();
        assertThat(attemptCount(orderId)).isZero();

        clock.set(deadline);
        jobs.run("PaymentDeadlineJob", deadline);
        assertThat(orderStatus(orderId)).isEqualTo("EXPIRED");
        assertThat(seatStatuses(hold.seatIds())).containsOnly("AVAILABLE");
    }

    private ApiClient.ApiResponse orderWrittenAfterEventCancel(HoldFixture hold) {
        UUID adminId = testData.admin("admin@test.local").id();
        try (RowLock seatLock = rowLock().lock("event_seat", hold.seatIds().getFirst())) {
            var order = CompletableFuture.supplyAsync(() -> requestOrder(hold.user().id(), hold.id()));
            seatLock.awaitBlocked(1);

            assertThat(cancelEvent(adminId, hold.event().id()).status()).isEqualTo(200);
            messages.drain();
            assertThat(unpublishedCount("event.cancelled", hold.event().id())).isZero();
            assertThat(order).isNotDone();

            seatLock.rollback();
            return order.join();
        }
    }
}
