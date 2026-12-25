package com.bilet.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.messaging.api.QueueNames;
import com.bilet.order.api.OrderPaid;
import com.bilet.support.IntegrationTest;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

@Tag("db")
@Import(NotificationNeighborStubs.class)
@TestPropertySource(properties = {
        "spring.rabbitmq.listener.simple.retry.initial-interval=50ms",
        "spring.rabbitmq.listener.simple.retry.multiplier=2",
        "spring.rabbitmq.listener.simple.retry.max-interval=150ms"
})
class NotificationRetryIT extends IntegrationTest {

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Test
    void NOT_01_smtp_kapali_dlq_ve_geri_tasima() {
        var paid = testData.paidOrder();
        mail.rejectAll(451);

        messages.deliver("order.paid", UUID.randomUUID(), "order.paid", new OrderPaid(paid.orderId()));

        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> messages.dlqDepth(QueueNames.NOTIFICATION_ORDER_PAID) == 1);

        assertThat(mail.count()).isZero();
        assertThat(jdbc.sql("SELECT status FROM orders WHERE id = :id")
                .param("id", paid.orderId()).query(String.class).single()).isEqualTo("PAID");

        mail.reset();
        Message dlqMessage = rabbitTemplate.receive(
                QueueNames.NOTIFICATION_ORDER_PAID + QueueNames.DLQ_SUFFIX, 2_000L);
        assertThat(dlqMessage).isNotNull();
        rabbitTemplate.send("", QueueNames.NOTIFICATION_ORDER_PAID, dlqMessage);

        messages.awaitIdle(List.of(QueueNames.NOTIFICATION_ORDER_PAID));

        assertThat(mail.count()).isEqualTo(1);
        assertThat(messages.dlqDepth(QueueNames.NOTIFICATION_ORDER_PAID)).isZero();
    }

    @Test
    void NOT_05_smtp_baglanir_ama_cevap_vermez() {
        var paid = testData.paidOrder();
        mail.hang();
        try {
            messages.deliver("order.paid", UUID.randomUUID(), "order.paid", new OrderPaid(paid.orderId()));

            assertThat(api.asUser(paid.userId()).get("/test/db").status()).isEqualTo(200);

            Awaitility.await()
                    .atMost(Duration.ofSeconds(25))
                    .pollInterval(Duration.ofMillis(100))
                    .until(() -> messages.dlqDepth(QueueNames.NOTIFICATION_ORDER_PAID) == 1);

            assertThat(api.asUser(paid.userId()).get("/test/db").status()).isEqualTo(200);
            assertThat(mail.count()).isZero();
            assertThat(jdbc.sql("SELECT count(*) FROM processed_message").query(Integer.class).single()).isZero();
            assertThat(jdbc.sql("SELECT status FROM orders WHERE id = :id")
                    .param("id", paid.orderId()).query(String.class).single()).isEqualTo("PAID");
            assertThat(sqlCounter.sqlStateCount("25P03")).isZero();
        } finally {
            mail.reset();
            messages.awaitIdle(List.of(QueueNames.NOTIFICATION_ORDER_PAID));
        }
    }
}
