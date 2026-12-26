package com.bilet.e2e;

import com.bilet.support.ApiClient;
import com.bilet.support.MutableClock;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

final class E2eEnvironment {

    static final String ADMIN_EMAIL = "admin@e2e.local";
    static final String ADMIN_PASSWORD = "e2e-admin-password";

    private static final String JWT_SECRET = "e2e-jwt-secret-key-at-least-32-bytes-long!!";
    private static final String WEBHOOK_SECRET = "e2e-psp-webhook-secret-key-32-bytes-long!!";
    private static final int APP_PORT = 8080;
    private static final int PSP_PORT = 8090;
    private static final int MAIL_API_PORT = 8025;
    private static final Network NETWORK = Network.newNetwork();

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18")
            .withDatabaseName("bilet")
            .withUsername("bilet")
            .withPassword("bilet")
            .withNetwork(NETWORK)
            .withNetworkAliases("postgres");

    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4-management-alpine")
            .withNetwork(NETWORK)
            .withNetworkAliases("rabbitmq");

    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.10-alpine")
            .withNetwork(NETWORK)
            .withNetworkAliases("redis")
            .withExposedPorts(6379);

    private static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.35.1")
            .withNetwork(NETWORK)
            .withNetworkAliases("mailpit")
            .withExposedPorts(MAIL_API_PORT)
            .waitingFor(Wait.forHttp("/readyz").forPort(MAIL_API_PORT));

    private static final GenericContainer<?> FAKE_PSP = service("fake-psp", "fake-psp", PSP_PORT);

    private static final GenericContainer<?> APP_1 = application("app-1");
    private static final GenericContainer<?> APP_2 = application("app-2");

    static {
        Startables.deepStart(APP_1, APP_2).join();
    }

    private E2eEnvironment() {}

    static BalancedApi api() {
        MutableClock clock = new MutableClock(Clock.systemUTC().instant(), () -> {});
        List<ApiClient> instances = Stream.of(APP_1, APP_2)
                .map(app -> new ApiClient(app.getMappedPort(APP_PORT), clock, JWT_SECRET, new JsonMapper()))
                .toList();
        return new BalancedApi(instances);
    }

    static String pspUrl() {
        return urlOf(FAKE_PSP, PSP_PORT);
    }

    static String mailUrl() {
        return urlOf(MAILPIT, MAIL_API_PORT);
    }

    private static GenericContainer<?> application(String name) {
        return service("app", name, APP_PORT)
                .dependsOn(POSTGRES, RABBIT, REDIS, MAILPIT, FAKE_PSP)
                .withEnv("SPRING_DATASOURCE_URL", "jdbc:postgresql://postgres:5432/bilet")
                .withEnv("POSTGRES_PASSWORD", POSTGRES.getPassword())
                .withEnv("SPRING_DATA_REDIS_HOST", "redis")
                .withEnv("SPRING_RABBITMQ_HOST", "rabbitmq")
                .withEnv("RABBITMQ_USER", RABBIT.getAdminUsername())
                .withEnv("RABBITMQ_PASSWORD", RABBIT.getAdminPassword())
                .withEnv("SPRING_MAIL_HOST", "mailpit")
                .withEnv("APP_PAYMENT_PSP_BASE_URL", "http://fake-psp:" + PSP_PORT)
                .withEnv("JWT_SECRET", JWT_SECRET)
                .withEnv("BOOTSTRAP_ADMIN_EMAIL", ADMIN_EMAIL)
                .withEnv("BOOTSTRAP_ADMIN_PASSWORD", ADMIN_PASSWORD);
    }

    private static GenericContainer<?> service(String module, String name, int port) {
        return new GenericContainer<>("eclipse-temurin:25-jre-alpine")
                .withNetwork(NETWORK)
                .withNetworkAliases(name)
                .withWorkingDirectory("/app")
                .withCopyFileToContainer(MountableFile.forHostPath(ProjectFiles.jarOf(module)), "/app/app.jar")
                .withCopyFileToContainer(
                        MountableFile.forClasspathResource("e2e/" + module + ".yml"), "/app/config/application.yml")
                .withCommand("java", "-Xmx512m", "-jar", "app.jar")
                .withEnv("PSP_WEBHOOK_SECRET", WEBHOOK_SECRET)
                .withExposedPorts(port)
                .withLogConsumer(new ContainerLog(name))
                .waitingFor(Wait.forHttp("/actuator/health/readiness").forPort(port)
                        .withStartupTimeout(Duration.ofMinutes(2)));
    }

    private static String urlOf(GenericContainer<?> container, int port) {
        return "http://" + container.getHost() + ":" + container.getMappedPort(port);
    }
}
