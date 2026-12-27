package com.bilet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.IntegrationTest;
import java.time.Duration;
import java.util.Map;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisCallback;
import org.testcontainers.containers.GenericContainer;

@Tag("http")
class IdentityRateLimitHttpIT extends IntegrationTest {

    @Autowired
    private GenericContainer<?> redisContainer;

    @Test
    void AUTH_08a_ayni_eposta_icin_altinci_giris() {
        var u1 = testData.u1();
        var u2 = testData.u2();

        for (int i = 0; i < 5; i++) {
            var bad = api.post("/auth/login", Map.of("email", u1.email(), "password", "yanlis-parola-1"));
            assertThat(bad.summary()).isEqualTo("401 BAD_CREDENTIALS");
        }

        var sixth = api.post("/auth/login", Map.of("email", u1.email(), "password", "parola-12345"));
        assertThat(sixth.summary()).isEqualTo("429 RATE_LIMITED");
        long retryAfter = Long.parseLong(sixth.header("Retry-After"));
        assertThat(retryAfter).isBetween(1L, 60L);

        var otherUser = api.post("/auth/login", Map.of("email", u2.email(), "password", "parola-12345"));
        assertThat(otherUser.status()).isEqualTo(200);

        redis.execute((RedisCallback<Object>) conn -> {
            conn.serverCommands().flushDb();
            return null;
        });

        var afterReset = api.post("/auth/login", Map.of("email", u1.email(), "password", "parola-12345"));
        assertThat(afterReset.status()).isEqualTo(200);
    }

    @Test
    void AUTH_08b_ayni_ipden_yirmi_birinci_istek() {
        for (int i = 1; i <= 10; i++) {
            var reg = api.post("/auth/register", Map.of("email", "ip" + i + "@x.com", "password", "parola-12345"));
            assertThat(reg.status()).isEqualTo(201);
        }
        for (int i = 1; i <= 10; i++) {
            var login = api.post("/auth/login", Map.of("email", "ip" + i + "@x.com", "password", "parola-12345"));
            assertThat(login.status()).isEqualTo(200);
        }

        var reg21 = api.post("/auth/register", Map.of("email", "ip11@x.com", "password", "parola-12345"));
        assertThat(reg21.summary()).isEqualTo("429 RATE_LIMITED");

        var login22 = api.post("/auth/login", Map.of("email", "ip1@x.com", "password", "parola-12345"));
        assertThat(login22.summary()).isEqualTo("429 RATE_LIMITED");

        assertThat(api.post("/auth/refresh", null).summary()).isEqualTo("429 RATE_LIMITED");
        assertThat(api.post("/auth/logout", null).summary()).isEqualTo("429 RATE_LIMITED");

        int count = jdbc.sql("SELECT count(*) FROM app_user").query(Integer.class).single();
        assertThat(count).isEqualTo(10);
    }

    @Test
    void AUTH_08c_redis_kapaliyken_giris() {
        var u1 = testData.u1();
        String containerId = redisContainer.getContainerId();
        var docker = redisContainer.getDockerClient();
        docker.pauseContainerCmd(containerId).exec();
        boolean paused = true;
        try {
            for (int i = 0; i < 5; i++) {
                var resp = api.post("/auth/login", Map.of("email", u1.email(), "password", "yanlis-parola-1"));
                assertThat(resp.summary()).isEqualTo("401 BAD_CREDENTIALS");
            }
            var sixth = api.post("/auth/login", Map.of("email", u1.email(), "password", "yanlis-parola-1"));
            assertThat(sixth.summary()).isEqualTo("429 RATE_LIMITED");
            assertThat(Long.parseLong(sixth.header("Retry-After"))).isBetween(1L, 60L);
            assertThat(metrics.delta("ratelimit.fallback")).isGreaterThanOrEqualTo(6.0);

            docker.unpauseContainerCmd(containerId).exec();
            paused = false;
            awaitRedisPing();
            redis.execute((RedisCallback<Object>) conn -> {
                conn.serverCommands().flushDb();
                return null;
            });

            double fallbackBefore = metrics.delta("ratelimit.fallback");
            var recovered = api.post("/auth/login", Map.of("email", u1.email(), "password", "parola-12345"));
            assertThat(recovered.status()).isEqualTo(200);
            assertThat(metrics.delta("ratelimit.fallback")).isEqualTo(fallbackBefore);
            assertThat(redis.keys("rate:*")).isNotEmpty();
        } finally {
            if (paused) {
                docker.unpauseContainerCmd(containerId).exec();
                awaitRedisPing();
            }
        }
    }

    private void awaitRedisPing() {
        Awaitility.await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(100))
                .until(() -> {
                    try {
                        return "PONG".equals(redis.execute((RedisCallback<String>) conn -> conn.ping()));
                    } catch (Exception ignored) {
                        return false;
                    }
                });
    }
}
