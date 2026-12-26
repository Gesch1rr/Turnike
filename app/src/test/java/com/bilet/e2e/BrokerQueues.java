package com.bilet.e2e;

import com.bilet.messaging.api.QueueNames;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.stream.Collectors;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.rabbitmq.RabbitMQContainer;

final class BrokerQueues {

    private final RabbitMQContainer rabbit;

    BrokerQueues(RabbitMQContainer rabbit) {
        this.rabbit = rabbit;
    }

    boolean idle() {
        return messageCounts().entrySet().stream()
                .filter(queue -> !isDeadLetter(queue.getKey()))
                .allMatch(queue -> queue.getValue() == 0);
    }

    Map<String, Long> nonEmptyDeadLetters() {
        return messageCounts().entrySet().stream()
                .filter(queue -> isDeadLetter(queue.getKey()) && queue.getValue() > 0)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private static boolean isDeadLetter(String queueName) {
        return queueName.endsWith(QueueNames.DLQ_SUFFIX);
    }

    private Map<String, Long> messageCounts() {
        ExecResult listed = listQueues();
        if (listed.getExitCode() != 0) {
            throw new IllegalStateException("Queue listing failed: " + listed.getStderr());
        }
        return listed.getStdout().lines()
                .filter(line -> !line.isBlank())
                .map(line -> line.split("\t"))
                .collect(Collectors.toMap(columns -> columns[0], columns -> Long.parseLong(columns[1].strip())));
    }

    private ExecResult listQueues() {
        try {
            return rabbit.execInContainer(
                    "rabbitmqctl", "-q", "list_queues", "--no-table-headers", "name", "messages");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Queue listing interrupted", e);
        }
    }
}
