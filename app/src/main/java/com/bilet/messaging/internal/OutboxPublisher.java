package com.bilet.messaging.internal;

import com.bilet.messaging.api.MessageEnvelope;
import com.bilet.messaging.api.QueueNames;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final long CONFIRM_TIMEOUT_SECONDS = 5L;

    private static final String CLAIM_SQL =
            "UPDATE outbox_event "
                    + "SET try_count = try_count + 1, next_try_at = :nextTryAt "
                    + "WHERE id IN ("
                    + "    SELECT id FROM outbox_event "
                    + "    WHERE published_at IS NULL AND next_try_at <= :now "
                    + "    ORDER BY next_try_at, id "
                    + "    LIMIT :limit "
                    + "    FOR NO KEY UPDATE SKIP LOCKED"
                    + ") "
                    + "RETURNING id, type, occurred_at, payload::text AS payload";

    private static final String MARK_PUBLISHED_SQL =
            "UPDATE outbox_event SET published_at = :now, last_error = NULL WHERE id = :id";

    private static final String RECORD_ERROR_SQL =
            "UPDATE outbox_event SET last_error = :error WHERE id = :id";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final RabbitTemplate rabbitTemplate;
    private final JsonMapper jsonMapper;
    private final OutboxProperties properties;
    private final Clock clock;
    private final Counter failedCounter;

    private record OutboxRow(UUID id, String type, Instant occurredAt, String payload) {}

    OutboxPublisher(
            JdbcClient jdbc,
            TransactionTemplate tx,
            RabbitTemplate rabbitTemplate,
            JsonMapper jsonMapper,
            OutboxProperties properties,
            Clock clock,
            MeterRegistry meterRegistry) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.rabbitTemplate = rabbitTemplate;
        this.jsonMapper = jsonMapper;
        this.properties = properties;
        this.clock = clock;
        this.failedCounter = meterRegistry.counter("job.failed", "job", "OutboxPublisher");
    }

    @Scheduled(fixedDelayString = "${app.jobs.outbox-publisher.interval}")
    void scheduled() {
        runOnce(clock.instant());
    }

    void runOnce(Instant now) {
        while (true) {
            List<OutboxRow> batch = claimBatch(now);
            if (batch.isEmpty()) {
                return;
            }
            for (OutboxRow row : batch) {
                publishOne(row, now);
            }
        }
    }

    private List<OutboxRow> claimBatch(Instant now) {
        OffsetDateTime nowTs = ts(now);
        OffsetDateTime nextTryTs = ts(now.plus(properties.retryDelay()));
        List<OutboxRow> rows = tx.execute(status -> jdbc.sql(CLAIM_SQL)
                .param("nextTryAt", nextTryTs)
                .param("now", nowTs)
                .param("limit", properties.batchSize())
                .query((rs, rn) -> new OutboxRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("type"),
                        rs.getTimestamp("occurred_at").toInstant(),
                        rs.getString("payload")))
                .list());
        return rows != null ? rows : List.of();
    }

    private void publishOne(OutboxRow row, Instant now) {
        try {
            JsonNode payloadNode = jsonMapper.readTree(row.payload());
            MessageEnvelope<JsonNode> envelope =
                    new MessageEnvelope<>(row.id(), row.type(), row.occurredAt(), payloadNode);
            byte[] body = jsonMapper.writeValueAsBytes(envelope);
            Message message = MessageBuilder.withBody(body)
                    .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                    .setContentEncoding(StandardCharsets.UTF_8.name())
                    .setMessageId(row.id().toString())
                    .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                    .build();

            CorrelationData correlation = new CorrelationData(row.id().toString());
            rabbitTemplate.send(QueueNames.EXCHANGE, row.type(), message, correlation);
            CorrelationData.Confirm confirm = correlation.getFuture().get(CONFIRM_TIMEOUT_SECONDS, TimeUnit.SECONDS);

            ReturnedMessage returned = correlation.getReturned();
            if (returned != null) {
                recordFailure(row.id(), "returned: " + returned.getReplyCode() + " " + returned.getReplyText());
                return;
            }
            if (!confirm.ack()) {
                recordFailure(row.id(), "nack: " + confirm.reason());
                return;
            }

            tx.executeWithoutResult(status -> jdbc.sql(MARK_PUBLISHED_SQL)
                    .param("now", ts(now))
                    .param("id", row.id())
                    .update());
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("Outbox publish failed id={} type={} reason={}", row.id(), row.type(), e.getClass().getSimpleName());
            recordFailure(row.id(), truncateError(e));
        }
    }

    private void recordFailure(UUID id, String error) {
        failedCounter.increment();
        try {
            tx.executeWithoutResult(status -> jdbc.sql(RECORD_ERROR_SQL)
                    .param("error", error)
                    .param("id", id)
                    .update());
        } catch (Exception ex) {
            log.warn("Could not record outbox error id={}", id);
        }
    }

    private static String truncateError(Exception e) {
        String msg = e.getMessage();
        String text = (msg == null || msg.isBlank()) ? e.getClass().getSimpleName() : e.getClass().getSimpleName() + ": " + msg;
        return text.length() > 500 ? text.substring(0, 500) : text;
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
