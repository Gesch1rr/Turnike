package com.bilet.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bilet.messaging.api.Outbox;
import com.bilet.messaging.api.ProcessedMessages;
import com.bilet.messaging.api.QueueNames;
import com.bilet.notification.NotificationNeighborStubs;
import com.bilet.order.api.CloseReason;
import com.bilet.order.api.OrderClosed;
import com.bilet.order.api.OrderPaid;
import com.bilet.support.IntegrationTest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("db")
@Import(NotificationNeighborStubs.class)
class MessagingDbIT extends IntegrationTest {

    @Autowired
    private Outbox outbox;

    @Autowired
    private ProcessedMessages processedMessages;

    @Autowired
    private TransactionTemplate tx;

    @Autowired
    private AmqpAdmin amqpAdmin;

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Test
    void MSG_01_outbox_bekleyen_sayisi_ve_yayin() {
        var paid = testData.paidOrder();
        jdbc.sql("DELETE FROM outbox_event").update();

        Instant t0 = clock.instant();
        tx.executeWithoutResult(s -> outbox.append(new OrderPaid(paid.orderId()), t0));

        assertThat(metrics.gauge("outbox.pending")).isEqualTo(1.0);
        messages.drain();
        assertThat(metrics.gauge("outbox.pending")).isEqualTo(0.0);
        assertThat(mail.count()).isEqualTo(1);
    }

    @Test
    void MSG_02_geri_alinan_transaction_olay_birakmaz() {
        var paid = testData.paidOrder();
        jdbc.sql("DELETE FROM outbox_event").update();
        Instant t0 = clock.instant();

        tx.executeWithoutResult(status -> {
            outbox.append(new OrderPaid(paid.orderId()), t0);
            status.setRollbackOnly();
        });
        messages.drain();

        assertThat(count("outbox_event")).isZero();
        assertThat(mail.count()).isZero();

        tx.executeWithoutResult(status -> outbox.append(new OrderPaid(paid.orderId()), t0));
        messages.drain();

        assertThat(count("outbox_event")).isEqualTo(1);
        assertThat(unpublishedCount()).isZero();
        assertThat(mail.count()).isEqualTo(1);

        assertThatThrownBy(() -> outbox.append(new OrderPaid(paid.orderId()), t0))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> processedMessages.markIfNew(QueueNames.NOTIFICATION_ORDER_PAID, UUID.randomUUID()))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void MSG_03_yayinlandi_ama_isaretlenemedi() {
        var paid = testData.paidOrder();
        jdbc.sql("DELETE FROM outbox_event").update();
        Instant t0 = clock.instant();
        tx.executeWithoutResult(s -> outbox.append(new OrderPaid(paid.orderId()), t0));
        UUID outboxId = jdbc.sql("SELECT id FROM outbox_event").query(UUID.class).single();

        faults.once("outbox_event", "BEFORE UPDATE", "NEW.published_at IS NOT NULL");

        jobs.run("OutboxPublisher", t0);
        messages.awaitIdle(List.of(QueueNames.NOTIFICATION_ORDER_PAID));

        assertThat(mail.count()).isEqualTo(1);
        assertThat(publishedAt(outboxId)).isNull();
        assertThat(tryCount(outboxId)).isEqualTo(1);

        jobs.run("OutboxPublisher", t0.plusSeconds(30).minusMillis(1));
        messages.awaitIdle(List.of(QueueNames.NOTIFICATION_ORDER_PAID));
        assertThat(tryCount(outboxId)).isEqualTo(1);

        jobs.run("OutboxPublisher", t0.plusSeconds(30));
        messages.awaitIdle(List.of(QueueNames.NOTIFICATION_ORDER_PAID));

        assertThat(publishedAt(outboxId)).isNotNull();
        assertThat(tryCount(outboxId)).isEqualTo(2);
        assertThat(mail.count()).isEqualTo(1);
        assertThat(count("processed_message")).isEqualTo(1);
    }

    @Test
    void MSG_08_surekli_hata_veren_outbox_kaydi() {
        Instant t0 = clock.instant();
        UUID badId = UUID.randomUUID();
        insertOutbox(badId, "bilinmeyen.olay", UUID.randomUUID(), "{}", t0.minusSeconds(1), null);
        tx.executeWithoutResult(s -> {
            for (int i = 0; i < 100; i++) {
                outbox.append(new OrderClosed(UUID.randomUUID(), CloseReason.DEADLINE), t0);
            }
        });

        jobs.run("OutboxPublisher", t0);

        assertThat(publishedCount()).isEqualTo(100);
        assertThat(publishedAt(badId)).isNull();
        assertThat(tryCount(badId)).isEqualTo(1);
        assertThat(nextTryAt(badId)).isEqualTo(t0.plusSeconds(30));
        assertThat(lastError(badId)).isNotBlank();

        jobs.run("OutboxPublisher", t0.plusSeconds(1));
        assertThat(tryCount(badId)).isEqualTo(1);
        assertThat(nextTryAt(badId)).isEqualTo(t0.plusSeconds(30));
    }

    @Test
    void MSG_09_yonlendirme_anahtarinin_kuyrugu_yok() {
        Instant t0 = clock.instant();
        UUID rowId = UUID.randomUUID();
        insertOutbox(rowId, "yeni.olay", UUID.randomUUID(), "{\"k\":1}", t0, null);

        jobs.run("OutboxPublisher", t0);
        assertThat(publishedAt(rowId)).isNull();
        assertThat(tryCount(rowId)).isEqualTo(1);
        assertThat(lastError(rowId)).isNotBlank();

        String tempQueue = "test.yeni-olay." + UUID.randomUUID();
        Queue queue = QueueBuilder.durable(tempQueue).build();
        Binding binding = BindingBuilder.bind(queue)
                .to(new TopicExchange(QueueNames.EXCHANGE, true, false))
                .with("yeni.olay");
        amqpAdmin.declareQueue(queue);
        amqpAdmin.declareBinding(binding);
        try {
            jobs.run("OutboxPublisher", t0.plusSeconds(30));
            assertThat(publishedAt(rowId)).isNotNull();
            Message received = rabbitTemplate.receive(tempQueue, 3_000L);
            assertThat(received).isNotNull();
            assertThat(received.getMessageProperties().getMessageId()).isEqualTo(rowId.toString());
        } finally {
            amqpAdmin.removeBinding(binding);
            amqpAdmin.deleteQueue(tempQueue);
        }
    }

    private void insertOutbox(UUID id, String type, UUID aggId, String payload, Instant now, Instant published) {
        jdbc.sql("INSERT INTO outbox_event (id, type, aggregate_id, payload, occurred_at, published_at, try_count, next_try_at) "
                        + "VALUES (:id, :type, :agg, CAST(:payload AS jsonb), :now, :pub, 0, :now)")
                .param("id", id).param("type", type).param("agg", aggId)
                .param("payload", payload).param("now", ts(now))
                .param("pub", published != null ? ts(published) : null)
                .update();
    }

    private int count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
    }

    private int publishedCount() {
        return jdbc.sql("SELECT count(*) FROM outbox_event WHERE published_at IS NOT NULL")
                .query(Integer.class).single();
    }

    private int unpublishedCount() {
        return jdbc.sql("SELECT count(*) FROM outbox_event WHERE published_at IS NULL")
                .query(Integer.class).single();
    }

    private Instant publishedAt(UUID id) {
        return jdbc.sql("SELECT published_at FROM outbox_event WHERE id = :id")
                .param("id", id).query(OffsetDateTime.class).optional()
                .map(OffsetDateTime::toInstant).orElse(null);
    }

    private int tryCount(UUID id) {
        return jdbc.sql("SELECT try_count FROM outbox_event WHERE id = :id")
                .param("id", id).query(Integer.class).single();
    }

    private Instant nextTryAt(UUID id) {
        return jdbc.sql("SELECT next_try_at FROM outbox_event WHERE id = :id")
                .param("id", id).query(OffsetDateTime.class).single().toInstant();
    }

    private String lastError(UUID id) {
        return jdbc.sql("SELECT last_error FROM outbox_event WHERE id = :id")
                .param("id", id).query(String.class).optional().orElse(null);
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
