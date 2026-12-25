package com.bilet.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.support.ApiClient;
import com.bilet.support.RowLock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

@Tag("yaris")
@TestPropertySource(properties = {
        "spring.datasource.hikari.connection-init-sql=SET lock_timeout = '10s'; SET statement_timeout = '15s'; SET idle_in_transaction_session_timeout = '15s'"
})
class OrderLockTimeoutRaceIT extends OrderTestSupport {

    @Test
    void ORD_12b_iptal_tuketicisi_gectikten_sonra_yazilan_siparis() {
        var admin = testData.admin("admin12b@test.local");
        var event = testData.standardEvent();
        var u1 = testData.u1();
        Instant t0 = clock.instant();
        var hold = testData.activeHold(event, u1, List.of(event.seatId(1), event.seatId(2)));

        UUID orderId;
        try (RowLock lock = rowLock()) {
            lock.lock("event_seat", event.seatId(1));

            CompletableFuture<ApiClient.ApiResponse> orderFuture = CompletableFuture.supplyAsync(
                    () -> api.asUser(u1.id()).post("/orders", createOrderBody(hold.id())));
            lock.awaitBlocked(1);

            assertThat(api.asAdmin(admin.id()).post("/admin/events/" + event.id() + "/cancel", null).status())
                    .isEqualTo(200);
            messages.drain();

            lock.rollback();
            var orderResp = orderFuture.join();
            assertThat(orderResp.status()).isEqualTo(201);
            orderId = UUID.fromString(orderResp.json().get("orderId").asString());
        }

        assertThatThrownBy(() -> txTemplate.executeWithoutResult(
                s -> orderPaymentApi.requirePayable(orderId, clock.instant())))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo(ErrorCode.EVENT_NOT_ON_SALE);

        Instant atDeadline = t0.plus(Duration.ofMinutes(10));
        clock.set(atDeadline);
        Boolean expired = txTemplate.execute(s -> orderPaymentApi.expire(orderId, atDeadline));
        assertThat(expired).isTrue();
        assertThat(orderStatus(orderId)).isEqualTo("EXPIRED");
        assertThat(seatStatus(event.seatId(1))).isEqualTo("AVAILABLE");
        assertThat(seatStatus(event.seatId(2))).isEqualTo("AVAILABLE");
    }
}
