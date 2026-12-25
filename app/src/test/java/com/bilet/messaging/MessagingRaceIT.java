package com.bilet.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.messaging.api.QueueNames;
import com.bilet.notification.NotificationNeighborStubs;
import com.bilet.support.IntegrationTest;
import com.bilet.support.RaceRunner;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.rabbitmq.client.GetResponse;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

@Tag("yaris")
@Import(NotificationNeighborStubs.class)
class MessagingRaceIT extends IntegrationTest {

    @Autowired
    private AmqpAdmin amqpAdmin;

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Test
    void GEN_11a_outbox_iki_instance_ayni_anda() throws Exception {
        int rounds = 20 * Integer.getInteger("yaris.kat", 1);
        String routingKey = "test.gen11a";
        String tempQueue = "test.gen11a." + UUID.randomUUID();
        Queue queue = QueueBuilder.durable(tempQueue).build();
        Binding binding = BindingBuilder.bind(queue)
                .to(new TopicExchange(QueueNames.EXCHANGE, true, false))
                .with(routingKey);
        amqpAdmin.declareQueue(queue);
        amqpAdmin.declareBinding(binding);
        try {
            for (int round = 0; round < rounds; round++) {
                jdbc.sql("DELETE FROM outbox_event").update();
                amqpAdmin.purgeQueue(tempQueue, false);
                Instant now = clock.instant();
                OffsetDateTime ts = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);

                jdbc.sql("INSERT INTO outbox_event (id, type, aggregate_id, payload, occurred_at, try_count, next_try_at) "
                                + "SELECT gen_random_uuid(), :type, gen_random_uuid(), '{\"n\":1}'::jsonb, :now, 0, :now "
                                + "FROM generate_series(1, 300)")
                        .param("type", routingKey).param("now", ts).update();

                Map<String, Integer> res = RaceRunner.race(2, i -> {
                    jobs.run("OutboxPublisher", now);
                    return "OK";
                });
                assertThat(res).containsEntry("OK", 2);
                assertThat(res.keySet()).noneMatch(k -> k.startsWith("!!"));

                List<String> receivedIds = new ArrayList<>();
                rabbitTemplate.execute(channel -> {
                    while (true) {
                        GetResponse resp = channel.basicGet(tempQueue, true);
                        if (resp == null) {
                            break;
                        }
                        receivedIds.add(resp.getProps().getMessageId());
                    }
                    return null;
                });
                Set<String> uniqueIds = new HashSet<>(receivedIds);
                assertThat(receivedIds)
                        .as("round %d received count", round)
                        .hasSize(300);
                assertThat(uniqueIds)
                        .as("round %d unique message ids", round)
                        .hasSize(300);
                assertThat(jdbc.sql("SELECT count(*) FROM outbox_event WHERE published_at IS NULL")
                        .query(Integer.class).single()).isZero();
            }
        } finally {
            amqpAdmin.removeBinding(binding);
            amqpAdmin.deleteQueue(tempQueue);
        }
    }
}
