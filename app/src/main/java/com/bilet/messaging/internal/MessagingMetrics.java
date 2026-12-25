package com.bilet.messaging.internal;

import com.bilet.messaging.api.QueueNames;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class MessagingMetrics {

    private static final String PENDING_OUTBOX_SQL =
            "SELECT count(*) FROM outbox_event WHERE published_at IS NULL";

    private final JdbcClient jdbc;
    private final AmqpAdmin amqpAdmin;

    MessagingMetrics(JdbcClient jdbc, AmqpAdmin amqpAdmin, MeterRegistry meterRegistry) {
        this.jdbc = jdbc;
        this.amqpAdmin = amqpAdmin;
        Gauge.builder("outbox.pending", this, MessagingMetrics::pendingOutboxCount)
                .register(meterRegistry);
        Gauge.builder("dlq.depth", this, MessagingMetrics::totalDlqDepth)
                .register(meterRegistry);
    }

    double pendingOutboxCount() {
        try {
            Long count = jdbc.sql(PENDING_OUTBOX_SQL).query(Long.class).single();
            return count != null ? count.doubleValue() : 0.0;
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    double totalDlqDepth() {
        long total = 0L;
        for (RabbitTopologyConfiguration.QueueBinding entry : RabbitTopologyConfiguration.BINDINGS) {
            try {
                QueueInformation info = amqpAdmin.getQueueInfo(entry.queue() + QueueNames.DLQ_SUFFIX);
                if (info != null) {
                    total += info.getMessageCount();
                }
            } catch (Exception e) {
                return Double.NaN;
            }
        }
        return (double) total;
    }
}
