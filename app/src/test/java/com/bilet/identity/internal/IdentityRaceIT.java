package com.bilet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.IntegrationTest;
import com.bilet.support.RaceRunner;
import java.util.Map;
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
}
