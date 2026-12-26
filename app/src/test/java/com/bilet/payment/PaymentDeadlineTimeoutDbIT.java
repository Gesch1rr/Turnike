package com.bilet.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.TestFixtures.OrderFixture;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

@Tag("db")
@TestPropertySource(properties = "app.payment.psp-read-timeout=300ms")
class PaymentDeadlineTimeoutDbIT extends PaymentIntegrationTest {

    @Test
    void PAY_18d_psp_donunca_sure_isi_uzamaz() {
        var event = testData.createEvent(
                "Donma Konseri", "Salon",
                clock.instant().plus(Duration.ofDays(30)),
                clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(29)),
                6, "PUBLISHED", 130);
        var users = testData.users(125);
        Instant now = clock.instant();

        List<OrderFixture> hardOrders = new ArrayList<>(60);
        List<OrderFixture> graceOrders = new ArrayList<>(60);
        List<OrderFixture> noAttemptOrders = new ArrayList<>(5);

        for (int i = 0; i < 60; i++) {
            var order = testData.pendingOrder(testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1))));
            jdbc.sql("UPDATE orders SET payment_deadline = :d WHERE id = :id")
                    .param("d", ts(now.minusSeconds(121))).param("id", order.id()).update();
            testData.orderWithOpenAttempt(order);
            hardOrders.add(order);
        }
        for (int i = 60; i < 120; i++) {
            var order = testData.pendingOrder(testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1))));
            jdbc.sql("UPDATE orders SET payment_deadline = :d WHERE id = :id")
                    .param("d", ts(now.minusSeconds(40))).param("id", order.id()).update();
            testData.orderWithOpenAttempt(order);
            graceOrders.add(order);
        }
        for (int i = 120; i < 125; i++) {
            var order = testData.pendingOrder(testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1))));
            jdbc.sql("UPDATE orders SET payment_deadline = :d WHERE id = :id")
                    .param("d", ts(now.minusSeconds(10))).param("id", order.id()).update();
            noAttemptOrders.add(order);
        }

        psp.hang();
        try {
            long start = System.nanoTime();
            jobs.run("PaymentDeadlineJob", now);
            long elapsedMs = Duration.ofNanos(System.nanoTime() - start).toMillis();

            assertThat(psp.calls("cancel")).isEqualTo(10);
            assertThat(elapsedMs).isLessThan(2_000L);
            for (OrderFixture o : noAttemptOrders) {
                assertThat(orderStatus(o.id())).isEqualTo("EXPIRED");
            }
            for (OrderFixture o : hardOrders) {
                assertThat(orderStatus(o.id())).isEqualTo("EXPIRED");
            }
            for (OrderFixture o : graceOrders) {
                assertThat(orderStatus(o.id())).isEqualTo("PENDING_PAYMENT");
            }
        } finally {
            psp.releaseHang();
        }
    }
}
