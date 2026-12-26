package com.bilet.support;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestSupportConfig.class)
@ExtendWith(InvariantsCheck.class)
public abstract class IntegrationTest {

    private static final String TRUNCATE_ALL =
            "TRUNCATE TABLE app_user, refresh_token, event, seat_hold, event_seat, orders, order_item, "
                    + "ticket, payment_attempt, refund, psp_webhook, outbox_event, processed_message "
                    + "RESTART IDENTITY CASCADE";

    @LocalServerPort
    protected int port;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    protected DataSource dataSource;

    @Autowired
    protected StringRedisTemplate redis;

    @Autowired
    protected MutableClock clock;

    @Autowired
    protected TestData testData;

    @Autowired
    protected ScriptedPsp psp;

    @Autowired
    protected MailStub mail;

    @Autowired
    protected Messages messages;

    @Autowired
    protected JobRunner jobs;

    @Autowired
    protected FaultTrigger faults;

    @Autowired
    protected SqlCounter sqlCounter;

    @Autowired
    protected Metrics metrics;

    @Autowired
    protected Logs logs;

    @Autowired
    protected JsonMapper jsonMapper;

    protected ApiClient api;

    @DynamicPropertySource
    static void registerSupportProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", TestContainers.POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", TestContainers.POSTGRES::getUsername);
        registry.add("spring.datasource.password", TestContainers.POSTGRES::getPassword);
        registry.add("app.scheduling.enabled", () -> "false");
        registry.add("app.gate.enabled", () -> "false");
        registry.add("app.auth.jwt.secret", () -> TestContainers.JWT_SECRET);
        registry.add("app.auth.bootstrap-admin.email", () -> "acilis@test.local");
        registry.add("app.auth.bootstrap-admin.password", () -> "parola-12345");
        registry.add("app.payment.webhook-secret", () -> TestContainers.WEBHOOK_SECRET);
        registry.add("app.payment.psp-base-url", TestContainers.PSP::baseUrl);
        registry.add("spring.mail.host", () -> "127.0.0.1");
        registry.add("spring.mail.port", () -> String.valueOf(TestContainers.MAIL.port()));
    }

    @BeforeEach
    void resetTestEnvironment(TestInfo testInfo) {
        configureHikariTimeout(testInfo.getTags().contains("yaris") ? 30_000L : 2_000L);
        faults.clear();
        jdbcTemplate.execute(TRUNCATE_ALL);
        flushRedisQuietly();
        messages.purgeAll();
        Instant dbNow = jdbc.sql("SELECT now()").query(OffsetDateTime.class).single().toInstant();
        clock.reset(dbNow);
        psp.reset();
        psp.configureWebhook("http://127.0.0.1:" + port + "/api/v1/psp/webhooks", TestContainers.WEBHOOK_SECRET, clock);
        mail.reset();
        sqlCounter.reset();
        metrics.reset();
        logs.start();
        api = new ApiClient(port, clock, TestContainers.JWT_SECRET, jsonMapper);
    }

    @AfterEach
    void cleanupTestEnvironment() {
        faults.clear();
        logs.stop();
        configureHikariTimeout(2_000L);
    }

    protected RowLock rowLock() {
        return new RowLock(
                TestContainers.POSTGRES.getJdbcUrl(),
                TestContainers.POSTGRES.getUsername(),
                TestContainers.POSTGRES.getPassword(),
                jdbc);
    }

    protected HikariDataSource hikariDataSource() {
        try {
            return dataSource.unwrap(HikariDataSource.class);
        } catch (SQLException e) {
            throw new IllegalStateException("Unable to unwrap HikariDataSource", e);
        }
    }

    protected void configureHikariTimeout(long millis) {
        HikariDataSource pool = hikariDataSource();
        pool.getHikariConfigMXBean().setConnectionTimeout(millis);
        // Havuz yeni süreyi kendiliğinden en geç 30 saniyede okur.
        ReflectionTestUtils.setField(pool.getHikariPoolMXBean(), "connectionTimeout", millis);
    }

    private void flushRedisQuietly() {
        try {
            redis.execute((RedisCallback<Object>) conn -> {
                conn.serverCommands().flushDb();
                return null;
            });
        } catch (Exception ignored) {
        }
    }
}
