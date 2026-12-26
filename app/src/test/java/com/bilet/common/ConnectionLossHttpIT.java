package com.bilet.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient.ApiResponse;
import com.bilet.support.IntegrationTest;
import com.bilet.support.RowLock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("http")
class ConnectionLossHttpIT extends IntegrationTest {

    @Test
    void GEN_05_jdbc_islemi_ortasinda_baglanti_koparsa_503_busy() throws Exception {
        var client = api.asUser(testData.u1().id());
        UUID first = createEvent("Satir-A");
        UUID second = createEvent("Satir-B");
        Supplier<ApiResponse> update = () -> client.post("/test/two-rows",
                Map.of("firstId", first, "secondId", second, "name", "Degisti"));

        ApiResponse lost;
        try (RowLock lock = rowLock()) {
            lock.lock("event", second);
            lost = sendAndCutConnection(lock, update);
        }

        assertBusy(lost);
        assertThat(eventNames()).containsExactly("Satir-A", "Satir-B");
        assertThat(update.get().status()).isEqualTo(200);
        assertThat(eventNames()).containsExactly("Degisti", "Degisti");
    }

    @Test
    void GEN_05_jpa_islemi_ortasinda_baglanti_koparsa_503_busy() throws Exception {
        Supplier<ApiResponse> register = () -> api.post("/auth/register",
                Map.of("email", "kopan@test.local", "password", "parola-12345"));

        ApiResponse lost;
        try (RowLock lock = rowLock()) {
            lock.execute("LOCK TABLE app_user IN ACCESS EXCLUSIVE MODE");
            lost = sendAndCutConnection(lock, register);
        }

        assertBusy(lost);
        assertThat(register.get().status()).isEqualTo(201);
    }

    @Test
    void GEN_05_jpa_okumasi_sirasinda_baglanti_koparsa_503_busy() throws Exception {
        var user = testData.u1();
        Supplier<ApiResponse> login = () -> api.post("/auth/login",
                Map.of("email", user.email(), "password", "parola-12345"));

        ApiResponse lost;
        try (RowLock lock = rowLock()) {
            lock.execute("LOCK TABLE app_user IN ACCESS EXCLUSIVE MODE");
            lost = sendAndCutConnection(lock, login);
        }

        assertBusy(lost);
        assertThat(login.get().status()).isEqualTo(200);
    }

    private ApiResponse sendAndCutConnection(RowLock lock, Supplier<ApiResponse> request) throws Exception {
        var response = CompletableFuture.supplyAsync(request);
        lock.awaitBlocked(1);
        List<Boolean> terminated = jdbc.sql(
                        "SELECT pg_terminate_backend(pid) FROM pg_stat_activity "
                                + "WHERE datname = current_database() AND wait_event_type = 'Lock'")
                .query(Boolean.class)
                .list();
        assertThat(terminated).containsExactly(true);
        return response.get(10, TimeUnit.SECONDS);
    }

    private static void assertBusy(ApiResponse response) {
        assertThat(response.summary()).isEqualTo("503 BUSY");
        assertThat(response.header("Retry-After")).isEqualTo("1");
        assertThat(response.header("Content-Type")).startsWith("application/problem+json");
        assertThat(response.body()).doesNotContain(
                "Exception", "SELECT", "UPDATE", "terminating", "com.bilet", "org.", "java.sql", "\tat ");
    }

    private UUID createEvent(String name) {
        Instant now = clock.instant();
        return testData.createEvent(name, "Salon", now.plus(Duration.ofDays(30)), now.minus(Duration.ofDays(1)),
                now.plus(Duration.ofDays(29)), 6, "PUBLISHED", 0).id();
    }

    private List<String> eventNames() {
        return jdbc.sql("SELECT name FROM event ORDER BY name").query(String.class).list();
    }
}
