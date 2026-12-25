package com.bilet.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.messaging.api.QueueNames;
import com.bilet.notification.NotificationNeighborStubs;
import com.bilet.order.api.OrderPaid;
import com.bilet.support.IntegrationTest;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

@Tag("db")
@Import(NotificationNeighborStubs.class)
@TestPropertySource(properties = {
        "spring.rabbitmq.listener.simple.retry.initial-interval=50ms",
        "spring.rabbitmq.listener.simple.retry.multiplier=2",
        "spring.rabbitmq.listener.simple.retry.max-interval=150ms"
})
class MessagingRetryIT extends IntegrationTest {

    @Test
    void MSG_07a_gecici_hata_sonra_duzelir() {
        var paid = testData.paidOrder();
        mail.rejectNext(3, 451);

        messages.deliver("order.paid", UUID.randomUUID(), "order.paid", new OrderPaid(paid.orderId()));
        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> mail.count() == 1);
        messages.awaitIdle(List.of(QueueNames.NOTIFICATION_ORDER_PAID));

        assertThat(mail.count()).isEqualTo(1);
        assertThat(messages.dlqDepth(QueueNames.NOTIFICATION_ORDER_PAID)).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM processed_message").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void MSG_07b_hata_surekli() {
        var paid = testData.paidOrder();
        mail.rejectAll(451);

        messages.deliver("order.paid", UUID.randomUUID(), "order.paid", new OrderPaid(paid.orderId()));

        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> messages.dlqDepth(QueueNames.NOTIFICATION_ORDER_PAID) == 1);

        assertThat(metrics.gauge("dlq.depth")).isEqualTo(1.0);
        assertThat(jdbc.sql("SELECT count(*) FROM processed_message").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT status FROM orders WHERE id = :id")
                .param("id", paid.orderId()).query(String.class).single()).isEqualTo("PAID");
    }
}
