package com.bilet.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.messaging.api.QueueNames;
import com.bilet.support.InvariantsCheck;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@Tag("db")
@TestPropertySource(properties = {
        "spring.rabbitmq.listener.simple.retry.initial-interval=50ms",
        "spring.rabbitmq.listener.simple.retry.multiplier=2",
        "spring.rabbitmq.listener.simple.retry.max-interval=150ms"
})
class OrderEventCancelRetryDbIT extends OrderTestSupport {

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Test
    void ORD_16_iptalde_bir_siparis_surekli_hata_verir() {
        var admin = testData.admin("admin16@test.local");
        var event = testData.standardEvent();
        var users = testData.users(6);
        List<UUID> orderIds = new ArrayList<>(6);
        for (int i = 0; i < 6; i++) {
            var paid = testData.paidOrder(testData.pendingOrder(
                    testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1)))));
            orderIds.add(paid.orderId());
        }
        orderIds.sort(java.util.Comparator.comparing(UUID::toString));
        UUID brokenOrderId = orderIds.get(1);

        faults.always("orders", "BEFORE UPDATE", "OLD.id = '" + brokenOrderId + "' AND NEW.status = 'REFUND_PENDING'");

        assertThat(api.asAdmin(admin.id()).post("/admin/events/" + event.id() + "/cancel", null).status())
                .isEqualTo(200);
        jobs.run("OutboxPublisher", clock.instant());

        Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> messages.dlqDepth(QueueNames.ORDER_EVENT_CANCELLED) == 1);
        messages.awaitIdle(List.of(QueueNames.ORDER_EVENT_CANCELLED));

        assertThat(jdbc.sql("SELECT count(*) FROM orders WHERE event_id = :id AND status = 'REFUND_PENDING'")
                .param("id", event.id()).query(Integer.class).single()).isEqualTo(5);
        assertThat(orderStatus(brokenOrderId)).isEqualTo("PAID");
        assertThat(metrics.gauge("dlq.depth")).isEqualTo(1.0);
        assertThat(metrics.delta("job.failed", "job", "EventCancelledConsumer")).isEqualTo(4.0);

        List<InvariantsCheck.Violation> violations = InvariantsCheck.check(jdbc, clock.instant().plus(Duration.ofMinutes(6)));
        assertThat(violations).hasSize(1);
        assertThat(violations.getFirst().rule()).isEqualTo("K14");
        assertThat(violations.getFirst().record()).contains(brokenOrderId.toString());

        faults.clear();
        Message dlqMessage = rabbitTemplate.receive(QueueNames.ORDER_EVENT_CANCELLED + QueueNames.DLQ_SUFFIX, 2000);
        assertThat(dlqMessage).isNotNull();
        rabbitTemplate.send(QueueNames.EXCHANGE, "event.cancelled", dlqMessage);

        messages.awaitIdle(List.of(QueueNames.ORDER_EVENT_CANCELLED));

        assertThat(jdbc.sql("SELECT count(*) FROM orders WHERE event_id = :id AND status = 'REFUND_PENDING'")
                .param("id", event.id()).query(Integer.class).single()).isEqualTo(6);
        for (UUID oid : orderIds) {
            assertThat(outboxCount("order.refund-requested", oid)).isEqualTo(1);
        }
        assertThat(messages.dlqDepth(QueueNames.ORDER_EVENT_CANCELLED)).isZero();
    }
}
