package com.bilet.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bilet.common.api.Role;
import com.nimbusds.jwt.SignedJWT;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@Tag("db")
class SupportIT extends IntegrationTest {

    @Autowired
    private AmqpAdmin amqpAdmin;

    @Autowired
    private ConnectionFactory connectionFactory;

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired private TransactionTemplate tx;
    @Autowired private JavaMailSender mailSender;
    @Autowired private MeterRegistry meterRegistry;

    @Test
    void all_five_standard_fixtures_pass_invariants() {
        assertThat(testData.standardEvent().seatIds()).hasSize(12);
        InvariantsCheck.assertClean(jdbc, clock.instant());
        assertThat(testData.activeHold().seatIds()).hasSize(2);
        InvariantsCheck.assertClean(jdbc, clock.instant());
        assertThat(testData.pendingOrder().totalMinor()).isEqualTo(20_000L);
        InvariantsCheck.assertClean(jdbc, clock.instant());
        assertThat(testData.orderWithOpenAttempt().amountMinor()).isEqualTo(20_000L);
        InvariantsCheck.assertClean(jdbc, clock.instant());
        var paid = testData.paidOrder();
        assertThat(paid.ticketCodes()).hasSize(2);
        assertThat(psp.capturedMinor()).isEqualTo(20_000L);
        InvariantsCheck.assertClean(jdbc, clock.instant());
    }

    @Test
    void invariants_check_catches_corrupted_data() {
        var paid = testData.paidOrder();
        long seatId = paid.order().hold().seatIds().getFirst();
        jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL WHERE id = :s")
                .param("s", seatId).update();
        assertThat(InvariantsCheck.check(jdbc, clock.instant())).anyMatch(v -> "K03".equals(v.rule()));
        assertThatThrownBy(() -> InvariantsCheck.assertClean(jdbc, clock.instant()))
                .isInstanceOf(AssertionError.class).hasMessageContaining("K03");
        jdbc.sql("UPDATE event_seat SET status = 'SOLD', hold_id = :h, owner_user_id = :u WHERE id = :s")
                .param("h", paid.holdId()).param("u", paid.userId()).param("s", seatId).update();
    }

    @Test
    void havuz_bekleme_suresi_degisince_hemen_uygulanir() throws Exception {
        List<Connection> held = new ArrayList<>();
        configureHikariTimeout(500L);
        try {
            for (int i = 0; i < hikariDataSource().getMaximumPoolSize(); i++) {
                held.add(hikariDataSource().getConnection());
            }
            long start = System.nanoTime();
            assertThatThrownBy(() -> hikariDataSource().getConnection())
                    .isInstanceOf(SQLTransientConnectionException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(1_500));
        } finally {
            for (Connection connection : held) {
                connection.close();
            }
        }
    }

    @Test
    void row_lock_await_blocked_detects_waiting_session() {
        var event = testData.standardEvent();
        try (RowLock lock = rowLock()) {
            lock.lock("event", event.id());
            var waiter = CompletableFuture.runAsync(() -> tx.executeWithoutResult(s ->
                    jdbc.sql("UPDATE event SET name = 'Yeni' WHERE id = :id").param("id", event.id()).update()));
            lock.awaitBlocked(1);
            assertThat(lock.blockedSessions()).isGreaterThanOrEqualTo(1);
            lock.rollback();
            waiter.join();
        }
    }

    @Test
    void fault_trigger_once_fails_only_first_attempt() {
        var event = testData.standardEvent();
        faults.once("event", "BEFORE UPDATE", "NEW.name = 'Hata'");
        assertThatThrownBy(() -> tx.executeWithoutResult(s ->
                jdbc.sql("UPDATE event SET name = 'Hata' WHERE id = :id").param("id", event.id()).update()))
                .isInstanceOf(DataAccessException.class);
        tx.executeWithoutResult(s ->
                jdbc.sql("UPDATE event SET name = 'Hata' WHERE id = :id").param("id", event.id()).update());
        assertThat(jdbc.sql("SELECT name FROM event WHERE id = :id").param("id", event.id()).query(String.class).single())
                .isEqualTo("Hata");
    }

    @Test
    void sql_counter_counts_queries_transactions_and_sqlstates() {
        var event = testData.standardEvent();
        sqlCounter.reset();
        try (RowLock lock = rowLock()) {
            lock.lock("event", event.id());
            assertThatThrownBy(() -> tx.executeWithoutResult(s ->
                    jdbc.sql("SELECT id FROM event WHERE id = :id FOR NO KEY UPDATE NOWAIT")
                            .param("id", event.id()).query(UUID.class).single()))
                    .isInstanceOf(DataAccessException.class);
        }
        assertThat(sqlCounter.transactions()).isEqualTo(1);
        assertThat(sqlCounter.countContaining("FOR NO KEY UPDATE NOWAIT")).isEqualTo(1);
        assertThat(sqlCounter.sqlStateCount("55P03")).isEqualTo(1);
    }

    @Test
    void scripted_psp_supports_capture_decline_cancel_refund_and_balance() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        String ref1 = UUID.randomUUID().toString();
        var pay = postJson(http, psp.baseUrl() + "/psp/v1/payments",
                Map.of("merchantReference", ref1, "amountMinor", 20_000, "currency", "TRY", "cardToken", "tok_ok"), null);
        assertThat(jsonMapper.readTree(pay.body()).get("status").asString()).isEqualTo("CAPTURED");
        assertThat(psp.calls("payments", ref1)).isEqualTo(1);

        var refResp = postJson(http, psp.baseUrl() + "/psp/v1/refunds",
                Map.of("merchantReference", ref1, "amountMinor", 20_000), "refund-key-1");
        assertThat(refResp.statusCode()).isEqualTo(200);
        assertThat(psp.capturedMinor()).isEqualTo(20_000L);
        assertThat(psp.refundedMinor()).isEqualTo(20_000L);

        psp.decline();
        var dec = postJson(http, psp.baseUrl() + "/psp/v1/payments",
                Map.of("merchantReference", UUID.randomUUID().toString(), "amountMinor", 10_000, "currency", "TRY", "cardToken", "tok_declined"), null);
        JsonNode decJson = jsonMapper.readTree(dec.body());
        assertThat(decJson.get("status").asString()).isEqualTo("DECLINED");
        assertThat(decJson.get("declineCode").asString()).isEqualTo("insufficient_funds");

        var cancel = postJson(http, psp.baseUrl() + "/psp/v1/payments/by-reference/" + UUID.randomUUID() + "/cancel", Map.of(), null);
        assertThat(jsonMapper.readTree(cancel.body()).get("status").asString()).isEqualTo("CANCELLED");

        var balResp = http.send(HttpRequest.newBuilder(URI.create(psp.baseUrl() + "/psp/v1/test/balance")).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(jsonMapper.readTree(balResp.body()).get("capturedMinor").asLong()).isEqualTo(20_000L);
    }

    @Test
    void mail_stub_captures_and_rejects_messages() {
        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setFrom("noreply@bilet.local");
        msg.setTo("u1@test.local");
        msg.setSubject("Biletleriniz");
        msg.setText("Merhaba");
        mailSender.send(msg);
        assertThat(mail.count()).isEqualTo(1);
        assertThat(mail.received().getFirst().subject()).isEqualTo("Biletleriniz");

        mail.rejectNext(1, 451);
        assertThatThrownBy(() -> mailSender.send(msg)).isInstanceOf(Exception.class);
        mailSender.send(msg);
        assertThat(mail.count()).isEqualTo(2);
    }

    @Test
    void race_runner_executes_concurrent_seat_claim_cleanly() throws Exception {
        var event = testData.standardEvent();
        var users = testData.users(20);
        long seatId = event.seatId(1);
        var now = clock.instant().atOffset(ZoneOffset.UTC);
        var exp = now.plusMinutes(10);
        Map<String, Integer> results = RaceRunner.race(20, i -> {
            UUID userId = users.get(i).id();
            UUID holdId = UUID.randomUUID();
            return tx.execute(status -> {
                jdbc.sql("INSERT INTO seat_hold (id, event_id, user_id, seat_count, status, expires_at, created_at, updated_at) "
                                + "VALUES (:id, :e, :u, 1, 'ACTIVE', :exp, :now, :now)")
                        .param("id", holdId).param("e", event.id()).param("u", userId).param("exp", exp).param("now", now).update();
                try {
                    int n = jdbc.sql("WITH p AS (SELECT id FROM event_seat WHERE id = :s AND status = 'AVAILABLE' FOR NO KEY UPDATE NOWAIT) "
                                    + "UPDATE event_seat e SET status = 'HELD', hold_id = :h, owner_user_id = :u, hold_expires_at = :exp "
                                    + "FROM p WHERE e.id = p.id")
                            .param("s", seatId).param("h", holdId).param("u", userId).param("exp", exp).update();
                    if (n == 1) return "OK";
                    status.setRollbackOnly();
                    return "UNAVAILABLE";
                } catch (DataAccessException e) {
                    status.setRollbackOnly();
                    return "CONTENDED";
                }
            });
        });
        assertThat(results.get("OK")).isEqualTo(1);
        assertThat(results.keySet()).noneMatch(k -> k.startsWith("!!"));
        assertThat(results.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(20);
    }

    @Test
    void clock_metrics_logs_job_runner_and_api_jwt_work() throws Exception {
        assertThat(clock.instant().getNano() % 1_000).isZero();
        redis.opsForValue().set("gate:test:1", "u1");
        clock.advanceKeepingRedis(Duration.ofSeconds(5));
        assertThat(redis.opsForValue().get("gate:test:1")).isEqualTo("u1");
        clock.advance(Duration.ofSeconds(5));
        assertThat(redis.opsForValue().get("gate:test:1")).isNull();

        Instant[] seen = new Instant[1];
        var req = new MockHttpServletRequest("GET", "/test");
        req.addHeader(ClockDriftFilter.HEADER, "PT-3S");
        new ClockDriftFilter(clock).doFilter(req, new MockHttpServletResponse(), (r, s) -> seen[0] = clock.instant());
        assertThat(seen[0]).isEqualTo(clock.instant().minusSeconds(3));

        UUID userId = UUID.randomUUID();
        var claims = SignedJWT.parse(api.signToken(userId, Role.USER)).getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo(userId.toString());
        assertThat(claims.getIssuer()).isEqualTo("bilet");
        assertThat(claims.getStringClaim("role")).isEqualTo("USER");

        meterRegistry.counter("support.test.counter", "k", "v").increment(2.0);
        assertThat(metrics.delta("support.test.counter", "k", "v")).isEqualTo(2.0);
        LoggerFactory.getLogger(SupportIT.class).error("support-log-sentinel");
        assertThat(logs.containsError("support-log-sentinel")).isTrue();
        assertThatThrownBy(() -> jobs.run("NonExistentJob")).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"classic", "quorum"})
    void await_idle_waits_until_consumer_acknowledges(String type) {
        String queue = "support.idle." + type;
        amqpAdmin.declareQueue(QueueBuilder.durable(queue).withArgument("x-queue-type", type).build());
        var finished = new AtomicBoolean();
        var container = new SimpleMessageListenerContainer(connectionFactory);
        container.setQueueNames(queue);
        container.setMessageListener(message -> {
            LockSupport.parkNanos(Duration.ofMillis(1_500).toNanos());
            finished.set(true);
        });
        container.start();
        try {
            rabbitTemplate.convertAndSend("", queue, "x");
            messages.awaitIdle(List.of(queue));
            assertThat(finished).isTrue();
        } finally {
            container.stop();
            amqpAdmin.deleteQueue(queue);
        }
    }

    @Test
    void api_client_reaches_application_with_token_and_drift() {
        var user = api.asUser(testData.u1().id());
        assertThat(api.get("/nope").summary()).startsWith("401 ");
        assertThat(user.get("/nope").summary()).startsWith("404 ");
        assertThat(user.withDrift(Duration.ofHours(2)).get("/nope").status()).isEqualTo(401);
    }

    private HttpResponse<String> postJson(HttpClient http, String url, Object body, String idemKey) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(body), StandardCharsets.UTF_8));
        if (idemKey != null) req.header("Idempotency-Key", idemKey);
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
