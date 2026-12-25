package com.bilet.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.messaging.api.QueueNames;
import com.bilet.order.api.OrderPaid;
import com.bilet.order.api.RefundReason;
import com.bilet.payment.api.PaymentRefunded;
import com.bilet.support.IntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

@Tag("db")
@Import(NotificationNeighborStubs.class)
class NotificationDbIT extends IntegrationTest {

    @Test
    void NOT_02_eposta_gitti_commit_olmadi() {
        var paid = testData.paidOrder();
        AtomicBoolean terminated = new AtomicBoolean();
        mail.onMessage(received -> {
            if (terminated.compareAndSet(false, true)) {
                jdbc.sql("SELECT pg_terminate_backend(pid) FROM pg_stat_activity "
                                + "WHERE datname = current_database() "
                                + "AND pid <> pg_backend_pid() "
                                + "AND state = 'idle in transaction'")
                        .query(Boolean.class)
                        .list();
            }
        });

        messages.deliver("order.paid", UUID.randomUUID(), "order.paid", new OrderPaid(paid.orderId()));
        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> mail.count() == 2);
        messages.awaitIdle(List.of(QueueNames.NOTIFICATION_ORDER_PAID));

        assertThat(mail.count()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT count(*) FROM processed_message").query(Integer.class).single()).isEqualTo(1);
        assertThat(messages.dlqDepth(QueueNames.NOTIFICATION_ORDER_PAID)).isZero();
        assertThat(logs.contains(paid.order().hold().user().email())).isFalse();
        for (String code : paid.ticketCodes()) {
            assertThat(logs.contains(code)).isFalse();
        }
    }

    @Test
    void NOT_03_eposta_siradayken_siparis_iptal_edildi() {
        var paid = testData.paidOrder();
        Instant t0 = clock.instant();
        OffsetDateTime now = OffsetDateTime.ofInstant(t0, ZoneOffset.UTC);

        jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL WHERE hold_id = :h")
                .param("h", paid.holdId()).update();
        jdbc.sql("UPDATE ticket SET status = 'VOID', voided_at = :now WHERE order_id = :o")
                .param("now", now).param("o", paid.orderId()).update();
        jdbc.sql("UPDATE orders SET status = 'REFUND_PENDING', close_reason = 'USER_CANCELLED', updated_at = :now WHERE id = :o")
                .param("now", now).param("o", paid.orderId()).update();

        messages.deliver("order.paid", UUID.randomUUID(), "order.paid", new OrderPaid(paid.orderId()));
        messages.awaitIdle(List.of(QueueNames.NOTIFICATION_ORDER_PAID));

        assertThat(mail.count()).isZero();
        assertThat(messages.dlqDepth(QueueNames.NOTIFICATION_ORDER_PAID)).isZero();

        UUID refundId = UUID.randomUUID();
        jdbc.sql("UPDATE orders SET status = 'REFUNDED', updated_at = :now WHERE id = :o")
                .param("now", now).param("o", paid.orderId()).update();
        jdbc.sql("INSERT INTO refund (id, attempt_id, order_id, reason, amount_minor, status, psp_refund_id, "
                        + "try_count, next_try_at, created_at, updated_at) "
                        + "VALUES (:id, :a, :o, 'USER_CANCELLED', :amt, 'SUCCEEDED', :pspRef, 1, :now, :now, :now)")
                .param("id", refundId).param("a", paid.attemptId()).param("o", paid.orderId())
                .param("amt", 20_000L).param("pspRef", "ref_" + refundId)
                .param("now", now).update();

        messages.deliver(
                "payment.refunded",
                UUID.randomUUID(),
                "payment.refunded",
                new PaymentRefunded(paid.orderId(), refundId, 20_000L, RefundReason.USER_CANCELLED));
        messages.awaitIdle(List.of(QueueNames.NOTIFICATION_PAYMENT_REFUNDED));

        assertThat(mail.count()).isEqualTo(1);
        assertThat(mail.received().getFirst().rawMessage()).contains("200,00 TL");
        assertThat(messages.dlqDepth(QueueNames.NOTIFICATION_PAYMENT_REFUNDED)).isZero();
    }
}
