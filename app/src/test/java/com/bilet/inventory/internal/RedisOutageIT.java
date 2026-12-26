package com.bilet.inventory.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.common.api.RateLimiter;
import com.bilet.inventory.InventoryGateIntegrationTest;
import com.bilet.support.RaceRunner;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.testcontainers.containers.GenericContainer;

@Tag("db")
@Import(RedisOutageIT.ProxiedRedis.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RedisOutageIT extends InventoryGateIntegrationTest {

    private static final int CALLERS = 40;
    private static final Duration CALL_LIMIT = Duration.ofSeconds(2);
    private static final Duration RECOVERY_LIMIT = Duration.ofSeconds(10);

    @Autowired
    private SeatGate seatGate;

    @Autowired
    private RateLimiter rateLimiter;

    @Autowired
    private RedisProxy redisProxy;

    @AfterEach
    void restoreProxy() {
        redisProxy.answer();
    }

    @Test
    @Order(1)
    void INV_16_AUTH_08_redis_yokken_acilan_uygulama_beklemez_ve_redis_gelince_toparlanir() throws Exception {
        assertThat(api.get("/actuator/health/liveness").status()).isEqualTo(200);
        assertThat(api.get("/actuator/health/readiness").status()).isEqualTo(200);
        assertCallersDoNotWait();

        redisProxy.answer();
        assertRecovers();

        metrics.reset();
        redisProxy.fallSilent();
        assertCallersDoNotWait();

        redisProxy.answer();
        assertRecovers();
    }

    @Test
    @Order(2)
    void INV_16_AUTH_08_donan_rediste_cagrilar_beklemez_ve_akis_acilinca_toparlanir() throws Exception {
        redisProxy.answer();
        assertRecovers();

        metrics.reset();
        redisProxy.freeze();
        assertThat(redisProxy.openSockets()).isPositive();
        assertCallersDoNotWait();
        assertThat(redisProxy.openSockets()).isPositive();

        redisProxy.unfreeze();
        assertRecovers();
    }

    private void assertCallersDoNotWait() throws InterruptedException {
        assertThat(RaceRunner.race(CALLERS, no -> timed(this::acquireSeat))).isEqualTo(Map.of("zamaninda", CALLERS));
        assertThat(RaceRunner.race(CALLERS, no -> timed(this::checkLimit))).isEqualTo(Map.of("zamaninda", CALLERS));
        assertThat(metrics.delta("gate.bypassed")).isEqualTo(CALLERS);
        assertThat(metrics.delta("ratelimit.bypassed")).isEqualTo(CALLERS);
    }

    private void assertRecovers() {
        Awaitility.await().atMost(RECOVERY_LIMIT).pollInterval(Duration.ofMillis(200))
                .until(this::acquireSeat);
        double bypassed = metrics.delta("ratelimit.bypassed");
        checkLimit();
        assertThat(metrics.delta("ratelimit.bypassed")).isEqualTo(bypassed);
    }

    private boolean acquireSeat() {
        return seatGate.acquire(UUID.randomUUID(), List.of(1L), UUID.randomUUID());
    }

    private void checkLimit() {
        rateLimiter.check("kesinti:" + UUID.randomUUID(), 1, Duration.ofMinutes(1));
    }

    private static String timed(Runnable call) {
        long start = System.nanoTime();
        call.run();
        return System.nanoTime() - start < CALL_LIMIT.toNanos() ? "zamaninda" : "gec";
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ProxiedRedis {

        @Bean
        RedisProxy redisProxy(GenericContainer<?> redisContainer) {
            return new RedisProxy(redisContainer.getHost(), redisContainer.getMappedPort(6379));
        }

        @Bean
        @Primary
        DataRedisConnectionDetails proxiedRedisDetails(RedisProxy proxy) {
            return new DataRedisConnectionDetails() {
                @Override
                public Standalone getStandalone() {
                    return Standalone.of("127.0.0.1", proxy.port());
                }
            };
        }
    }
}
