package com.bilet.support;

import java.util.concurrent.CompletableFuture;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

final class TestContainers {

    static final String JWT_SECRET = "test-jwt-secret-key-at-least-32-bytes-long!!";
    static final String WEBHOOK_SECRET = "test-psp-webhook-secret-key-32-bytes-long!!";

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18")
            .withDatabaseName("bilet")
            .withUsername("bilet")
            .withPassword("bilet")
            .withCommand("postgres", "-c", "fsync=off", "-c", "max_connections=300");

    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4-management-alpine")
            .withEnv("RABBITMQ_SERVER_ADDITIONAL_ERL_ARGS", "-rabbit quorum_tick_interval 100")
            .withCopyToContainer(
                    Transferable.of("collect_statistics_interval = 100\n"), "/etc/rabbitmq/conf.d/90-test.conf");

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.10-alpine")
            .withExposedPorts(6379);

    static final ScriptedPsp PSP = ScriptedPsp.start();

    static final MailStub MAIL = MailStub.start();

    static {
        CompletableFuture.allOf(
                CompletableFuture.runAsync(POSTGRES::start),
                CompletableFuture.runAsync(RABBIT::start),
                CompletableFuture.runAsync(REDIS::start)
        ).join();
    }

    private TestContainers() {}
}
