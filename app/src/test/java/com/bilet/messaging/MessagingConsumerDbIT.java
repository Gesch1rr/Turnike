package com.bilet.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.messaging.api.QueueNames;
import com.bilet.notification.NotificationNeighborStubs;
import com.bilet.order.api.OrderPaid;
import com.bilet.order.api.RefundReason;
import com.bilet.payment.api.PaymentRefunded;
import com.bilet.support.IntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

@Tag("db")
@Import(NotificationNeighborStubs.class)
class MessagingConsumerDbIT extends IntegrationTest {

    @Test
    void MSG_05_mesajlar_ters_sirada_gelir() {
        var paid = testData.paidOrder();
        Instant t0 = clock.instant();
        OffsetDateTime now = OffsetDateTime.ofInstant(t0, ZoneOffset.UTC);
        UUID refundId = UUID.randomUUID();

        jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL WHERE hold_id = :h")
                .param("h", paid.holdId()).update();
        jdbc.sql("UPDATE ticket SET status = 'VOID', voided_at = :now WHERE order_id = :o")
                .param("now", now).param("o", paid.orderId()).update();
        jdbc.sql("UPDATE orders SET status = 'REFUNDED', close_reason = 'USER_CANCELLED', updated_at = :now WHERE id = :o")
                .param("now", now).param("o", paid.orderId()).update();
        jdbc.sql("INSERT INTO refund (id, attempt_id, order_id, reason, amount_minor, status, psp_refund_id, "
                        + "try_count, next_try_at, created_at, updated_at) "
                        + "VALUES (:id, :a, :o, 'USER_CANCELLED', :amt, 'SUCCEEDED', :pspRef, 1, :now, :now, :now)")
                .param("id", refundId).param("a", paid.attemptId()).param("o", paid.orderId())
                .param("amt", paid.order().totalMinor()).param("pspRef", "ref_" + refundId)
                .param("now", now).update();

        messages.deliver(
                "payment.refunded",
                UUID.randomUUID(),
                "payment.refunded",
                new PaymentRefunded(paid.orderId(), refundId, paid.order().totalMinor(), RefundReason.USER_CANCELLED));
        messages.deliver(
                "order.paid",
                UUID.randomUUID(),
                "order.paid",
                new OrderPaid(paid.orderId()));

        messages.awaitIdle(List.of(
                QueueNames.NOTIFICATION_PAYMENT_REFUNDED,
                QueueNames.NOTIFICATION_ORDER_PAID));

        assertThat(mail.count()).isEqualTo(1);
        assertThat(mail.received().getFirst().rawMessage()).contains("200,00 TL");
        assertThat(messages.dlqDepth(QueueNames.NOTIFICATION_ORDER_PAID)).isZero();
        assertThat(messages.dlqDepth(QueueNames.NOTIFICATION_PAYMENT_REFUNDED)).isZero();
    }

    @Test
    void MSG_06_cozulemeyen_mesaj() {
        var paid = testData.paidOrder();
        long startNanos = System.nanoTime();

        messages.deliverRaw("order.paid", "{\"id\":");
        messages.deliver("order.paid", UUID.randomUUID(), "bilinmeyen.olay", Map.of("orderId", paid.orderId()));
        messages.deliver("order.paid", UUID.randomUUID(), "order.paid", Map.of());

        Awaitility.await()
                .atMost(Duration.ofSeconds(3))
                .pollInterval(Duration.ofMillis(25))
                .until(() -> messages.dlqDepth(QueueNames.NOTIFICATION_ORDER_PAID) == 3);
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
        assertThat(elapsedMs).isLessThan(1_000L);
        assertThat(mail.count()).isZero();

        messages.deliver("order.paid", UUID.randomUUID(), "order.paid", new OrderPaid(paid.orderId()));
        messages.awaitIdle(List.of(QueueNames.NOTIFICATION_ORDER_PAID));

        assertThat(mail.count()).isEqualTo(1);
        assertThat(messages.dlqDepth(QueueNames.NOTIFICATION_ORDER_PAID)).isEqualTo(3);
    }
}
