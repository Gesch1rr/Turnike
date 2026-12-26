package com.bilet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient.ApiResponse;
import com.bilet.support.IntegrationTest;
import com.bilet.support.RaceRunner;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisCallback;

@Tag("yaris")
class IdentityRaceIT extends IntegrationTest {

    @Autowired
    private BootstrapAdminInitializer bootstrapAdmin;

    @Test
    void AUTH_02_ayni_eposta_ile_eszamanli_kayit() throws Exception {
        int rounds = 40 * Integer.getInteger("yaris.kat", 1);
        for (int round = 0; round < rounds; round++) {
            jdbcTemplate.execute("TRUNCATE TABLE app_user CASCADE");
            redis.execute((RedisCallback<Object>) conn -> {
                conn.serverCommands().flushDb();
                return null;
            });
            Map<String, Integer> counts = RaceRunner.race(10, i ->
                    api.post("/auth/register", Map.of("email", "yeni@x.com", "password", "parola-12345")).summary());
            assertThat(counts.keySet()).noneMatch(k -> k.startsWith("!!"));
            assertThat(counts.get("201")).isEqualTo(1);
            assertThat(counts.get("409 EMAIL_TAKEN")).isEqualTo(9);
            int rows = jdbc.sql("SELECT count(*) FROM app_user").query(Integer.class).single();
            assertThat(rows).isEqualTo(1);
        }
    }

    @Test
    void AUTH_09a_iki_instance_ilk_admini_ayni_anda_olusturur() throws Exception {
        int rounds = 40 * Integer.getInteger("yaris.kat", 1);
        for (int round = 0; round < rounds; round++) {
            jdbcTemplate.execute("TRUNCATE TABLE app_user CASCADE");
            Map<String, Integer> counts = RaceRunner.race(8, i -> {
                bootstrapAdmin.ensureAdmin(" Admin@Test.Local ", "parola-admin-1");
                return "OK";
            });
            assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of("OK", 8));
            var row = jdbc.sql("SELECT email, role FROM app_user")
                    .query((rs, n) -> Map.entry(rs.getString("email"), rs.getString("role")))
                    .list();
            assertThat(row).containsExactly(Map.entry("admin@test.local", "ADMIN"));
        }

        var login = api.post("/auth/login", Map.of("email", "admin@test.local", "password", "parola-admin-1"));
        assertThat(login.status()).isEqualTo(200);
        String token = login.json().get("accessToken").asString();
        assertThat(api.withToken(token).get("/admin/events").status()).isEqualTo(200);
    }

    @Test
    void AUTH_10_iki_sekme_ayni_anda_yeniler() throws Exception {
        var u1 = testData.u1();
        var login = api.post("/auth/login", Map.of("email", u1.email(), "password", "parola-12345"));
        assertThat(login.status()).isEqualTo(200);
        String currentRt = extractRefreshToken(login.header("Set-Cookie"));

        int rounds = 20 * Integer.getInteger("yaris.kat", 1);
        for (int round = 0; round < rounds; round++) {
            redis.execute((RedisCallback<Object>) conn -> {
                conn.serverCommands().flushDb();
                return null;
            });
            String rt = currentRt;
            AtomicReference<String> nextRt = new AtomicReference<>();
            Map<String, Integer> counts = RaceRunner.race(2, i -> {
                var resp = refresh(rt);
                if (resp.status() == 200) {
                    nextRt.set(extractRefreshToken(resp.header("Set-Cookie")));
                }
                return resp.summary();
            });
            assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(
                    "200", 1,
                    "401 INVALID_REFRESH_TOKEN", 1));
            assertThat(nextRt.get()).isNotBlank().isNotEqualTo(rt);
            int revoked = jdbc.sql("SELECT count(*) FROM refresh_token WHERE revoked_at IS NOT NULL")
                    .query(Integer.class).single();
            assertThat(revoked).isZero();
            currentRt = nextRt.get();
        }

        redis.execute((RedisCallback<Object>) conn -> {
            conn.serverCommands().flushDb();
            return null;
        });
        assertThat(refresh(currentRt).status()).isEqualTo(200);
    }

    @Test
    void AUTH_11_yeniden_kullanim_yenilemeyle_yarissa_da_acik_oturum_kalmaz() throws Exception {
        var u1 = testData.u1();
        int rounds = 100 * Integer.getInteger("yaris.kat", 1);
        for (int round = 0; round < rounds; round++) {
            var login = api.post("/auth/login", Map.of("email", u1.email(), "password", "parola-12345"));
            String stolen = extractRefreshToken(login.header("Set-Cookie"));
            String current = extractRefreshToken(refresh(stolen).header("Set-Cookie"));
            clock.advance(Duration.ofSeconds(11));

            RaceRunner.race(2, i -> refresh(i == 0 ? stolen : current).summary());

            int live = jdbc.sql("SELECT count(*) FROM refresh_token WHERE revoked_at IS NULL")
                    .query(Integer.class).single();
            assertThat(live).as("tur %d", round).isZero();
        }
    }

    private ApiResponse refresh(String token) {
        return api.withHeader("Cookie", RefreshTokenService.COOKIE_NAME + "=" + token).post("/auth/refresh", null);
    }

    private static String extractRefreshToken(String setCookie) {
        assertThat(setCookie).isNotNull().startsWith(RefreshTokenService.COOKIE_NAME + "=");
        int semi = setCookie.indexOf(';');
        String pair = semi < 0 ? setCookie : setCookie.substring(0, semi);
        return pair.substring((RefreshTokenService.COOKIE_NAME + "=").length());
    }
}
