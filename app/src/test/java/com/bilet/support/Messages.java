package com.bilet.support;

import com.bilet.messaging.api.MessageEnvelope;
import com.bilet.messaging.api.QueueNames;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class Messages {

    private static final Duration SETTLE = Duration.ofMillis(400);
    private static final List<String> MAIN_QUEUES = List.of(
            QueueNames.ORDER_EVENT_CANCELLED,
            QueueNames.PAYMENT_ORDER_CLOSED,
            QueueNames.PAYMENT_REFUND_REQUESTED,
            QueueNames.NOTIFICATION_ORDER_PAID,
            QueueNames.NOTIFICATION_PAYMENT_REFUNDED
    );

    private final RabbitTemplate rabbitTemplate;
    private final AmqpAdmin amqpAdmin;
    private final JobRunner jobRunner;
    private final MutableClock clock;
    private final JsonMapper jsonMapper;
    private final String managementUrl;
    private final String basicAuth;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    public Messages(
            RabbitTemplate rabbitTemplate,
            AmqpAdmin amqpAdmin,
            JobRunner jobRunner,
            MutableClock clock,
            JsonMapper jsonMapper,
            String managementUrl,
            String username,
            String password) {
        this.rabbitTemplate = rabbitTemplate;
        this.amqpAdmin = amqpAdmin;
        this.jobRunner = jobRunner;
        this.clock = clock;
        this.jsonMapper = jsonMapper;
        this.managementUrl = managementUrl;
        this.basicAuth = "Basic " + Base64.getEncoder()
                .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    public void drain() {
        jobRunner.run("OutboxPublisher", clock.instant());
        awaitIdle(MAIN_QUEUES);
    }

    public void awaitIdle(List<String> queues) {
        Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(50))
                .during(SETTLE)
                .until(() -> queues.stream().allMatch(q -> queueDepth(q) == 0 && brokerTotal(q) == 0));
    }

    public void deliver(String routingKey, MessageEnvelope<?> envelope) {
        deliverRaw(routingKey, jsonMapper.writeValueAsString(envelope), envelope.id().toString());
    }

    public void deliver(String routingKey, UUID messageId, String type, Object payload) {
        deliver(routingKey, new MessageEnvelope<>(messageId, type, clock.instant(), payload));
    }

    public void deliverRaw(String routingKey, String rawJson) {
        deliverRaw(routingKey, rawJson, UUID.randomUUID().toString());
    }

    public void deliverRaw(String routingKey, String rawJson, String messageId) {
        Message message = MessageBuilder.withBody(rawJson.getBytes(StandardCharsets.UTF_8))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setMessageId(messageId)
                .build();
        rabbitTemplate.send(QueueNames.EXCHANGE, routingKey, message);
    }

    public int queueDepth(String queueName) {
        QueueInformation info = amqpAdmin.getQueueInfo(queueName);
        return info != null ? Math.toIntExact(info.getMessageCount()) : 0;
    }

    public int dlqDepth(String queueName) {
        return queueDepth(queueName + QueueNames.DLQ_SUFFIX);
    }

    public void purgeAll() {
        for (String q : MAIN_QUEUES) {
            purgeIfExists(q);
            purgeIfExists(q + QueueNames.DLQ_SUFFIX);
        }
    }

    private int brokerTotal(String queueName) {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(managementUrl + "/api/queues/%2F/" + queueName
                        + "?disable_stats=true&enable_queue_totals=true"))
                .header("Authorization", basicAuth)
                .timeout(Duration.ofSeconds(2))
                .GET()
                .build();
        try {
            HttpResponse<String> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 404) {
                return 0;
            }
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Queue status failed: " + response.statusCode());
            }
            JsonNode node = jsonMapper.readTree(response.body());
            return node.path("messages_ready").asInt(0) + node.path("messages_unacknowledged").asInt(0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Queue status interrupted", e);
        }
    }

    private void purgeIfExists(String queueName) {
        if (amqpAdmin.getQueueInfo(queueName) != null) {
            amqpAdmin.purgeQueue(queueName, false);
        }
    }
}
