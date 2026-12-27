package com.bilet.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient;
import com.bilet.support.IntegrationTest;
import com.bilet.support.RowLock;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

@Tag("http")
class CommonHttpIT extends IntegrationTest {

    @Test
    void GEN_02a_utc_olmayan_sunucuda_zaman_ve_saat_dilimsiz_sutun_yok() {
        assertThat(ZoneId.systemDefault()).isEqualTo(ZoneId.of("Europe/Istanbul"));

        var user = testData.u1();
        var response = api.asUser(user.id()).get("/test/instant");

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.json().get("instant").asString()).isEqualTo("2027-06-01T18:00:00Z");

        List<String> columnsWithoutTimeZone = jdbc.sql(
                        "SELECT table_name || '.' || column_name FROM information_schema.columns "
                                + "WHERE table_schema = current_schema() "
                                + "AND table_name <> 'flyway_schema_history' "
                                + "AND data_type = 'timestamp without time zone'")
                .query(String.class)
                .list();
        assertThat(columnsWithoutTimeZone).isEmpty();

        Integer columnsWithTimeZone = jdbc.sql(
                        "SELECT count(*) FROM information_schema.columns "
                                + "WHERE table_schema = current_schema() "
                                + "AND table_name <> 'flyway_schema_history' "
                                + "AND data_type = 'timestamp with time zone'")
                .query(Integer.class)
                .single();
        assertThat(columnsWithTimeZone).isPositive();
    }

    @Test
    void GEN_05_baglanti_havuzu_dolu_503_busy() throws Exception {
        var user = testData.u1();
        List<Connection> held = new ArrayList<>(20);
        ApiClient.ApiResponse busy;
        Duration elapsed;
        try {
            for (int i = 0; i < 20; i++) {
                held.add(dataSource.getConnection());
            }
            long start = System.nanoTime();
            busy = api.asUser(user.id()).get("/test/db");
            elapsed = Duration.ofNanos(System.nanoTime() - start);
        } finally {
            for (Connection conn : held) {
                try {
                    conn.close();
                } catch (Exception ignored) {
                }
            }
        }

        assertThat(elapsed).isBetween(Duration.ofSeconds(2), Duration.ofSeconds(3));
        assertThat(busy.status()).isEqualTo(503);
        assertThat(busy.code()).isEqualTo("BUSY");
        assertThat(busy.header("Retry-After")).isEqualTo("1");
        assertThat(busy.header("Content-Type")).startsWith("application/problem+json");
        assertThat(busy.body()).doesNotContain(
                "Exception", "Hikari", "SELECT", "com.bilet", "org.springframework", "java.sql", "\tat ");

        var ok = api.asUser(user.id()).get("/test/db");
        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.json().get("ok").asInt()).isEqualTo(1);
    }

    @Test
    void GEN_06b_kilit_hic_acilmaz_dort_deneme_sonra_503_busy() {
        var user = testData.u1();
        Instant t0 = clock.instant();
        var eventA = testData.createEvent("Satir-A", "Salon", t0.plus(Duration.ofDays(30)),
                t0.minus(Duration.ofDays(1)), t0.plus(Duration.ofDays(29)), 6, "PUBLISHED", 0);
        var eventB = testData.createEvent("Satir-B", "Salon", t0.plus(Duration.ofDays(30)),
                t0.minus(Duration.ofDays(1)), t0.plus(Duration.ofDays(29)), 6, "PUBLISHED", 0);
        sqlCounter.reset();

        ApiClient.ApiResponse response;
        Duration elapsed;
        try (RowLock lock = rowLock()) {
            lock.lock("event", eventA.id());
            long start = System.nanoTime();
            response = api.asUser(user.id()).post("/test/two-rows", Map.of(
                    "firstId", eventA.id(),
                    "secondId", eventB.id(),
                    "name", "Degisti"));
            elapsed = Duration.ofNanos(System.nanoTime() - start);
        }

        assertThat(response.status()).isEqualTo(503);
        assertThat(response.code()).isEqualTo("BUSY");
        assertThat(response.header("Retry-After")).isEqualTo("1");
        assertThat(response.header("Content-Type")).startsWith("application/problem+json");
        assertThat(sqlCounter.transactions()).isEqualTo(4);
        assertThat(sqlCounter.sqlStateCount("55P03")).isEqualTo(4);
        assertThat(elapsed).isBetween(Duration.ofSeconds(7), Duration.ofSeconds(12));
        assertThat(eventName(eventA.id())).isEqualTo("Satir-A");
        assertThat(eventName(eventB.id())).isEqualTo("Satir-B");
    }

    @Test
    void GEN_08_bozuk_istek_govdeleri_400_ve_deger_loglanmaz() {
        var client = api.asUser(testData.u1().id());
        String validId = UUID.randomUUID().toString();

        var unclosed = client.postRaw("/test/echo",
                "{\"id\": \"" + validId + "\", \"password\": \"gizli-deger-123\"");
        assertValidationFailed(unclosed);
        assertThat(unclosed.body()).doesNotContain("gizli-deger-123");

        var empty = client.postRaw("/test/echo", "{}");
        assertValidationFailed(empty);
        assertThat(errorFields(empty)).contains("id");

        var badUuid = client.postRaw("/test/echo", "{\"id\": \"abc\"}");
        assertValidationFailed(badUuid);
        assertThat(errorFields(badUuid)).contains("id");
        assertThat(badUuid.body()).doesNotContain("\"abc\"");

        var wrongElement = client.postRaw("/test/echo",
                "{\"id\": \"" + validId + "\", \"seatIds\": [\"x\"]}");
        assertValidationFailed(wrongElement);
        assertThat(errorFields(wrongElement)).anyMatch(f -> f.startsWith("seatIds"));

        var nullElement = client.postRaw("/test/echo",
                "{\"id\": \"" + validId + "\", \"seatIds\": [null]}");
        assertValidationFailed(nullElement);
        assertThat(errorFields(nullElement)).anyMatch(f -> f.startsWith("seatIds"));

        assertThat(logs.contains("gizli-deger-123")).isFalse();
    }

    @Test
    void GEN_09a_istekte_bilinmeyen_alan_yok_sayilir() {
        var client = api.asUser(testData.u1().id());
        UUID id = UUID.randomUUID();

        var response = client.postRaw("/test/echo",
                "{\"id\": \"" + id + "\", \"seatIds\": [1, 2], \"password\": \"ok\", \"kampanya\": \"X\"}");

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.json().get("id").asString()).isEqualTo(id.toString());
        assertThat(response.json().has("kampanya")).isFalse();
        assertThat(response.body()).doesNotContain("kampanya");
    }

    @Test
    void GEN_15b_izinli_kok_yoksa_cors_basligi_yazilmaz() {
        var response = api.withHeader("Origin", "http://localhost:5173").get("/events");

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.headers().keySet()).noneMatch(name -> name.startsWith("access-control-"));
    }

    @Test
    void GEN_16_sema_ayari_kapaliyken_401_ve_sema_sizmaz() {
        String root = "http://127.0.0.1:" + port;

        assertThat(api.get(root + "/v3/api-docs").summary()).isEqualTo("401 UNAUTHENTICATED");
        assertThat(api.get(root + "/swagger-ui.html").summary()).isEqualTo("401 UNAUTHENTICATED");
        assertThat(api.asUser(testData.u1().id()).get(root + "/v3/api-docs").summary()).isEqualTo("404 NOT_FOUND");
    }

    private void assertValidationFailed(ApiClient.ApiResponse response) {
        assertThat(response.status()).isEqualTo(400);
        assertThat(response.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(response.header("Content-Type")).startsWith("application/problem+json");
        assertThat(errorFields(response)).isNotEmpty();
    }

    private List<String> errorFields(ApiClient.ApiResponse response) {
        JsonNode errors = response.json().get("errors");
        List<String> fields = new ArrayList<>();
        if (errors != null && errors.isArray()) {
            for (JsonNode item : errors) {
                JsonNode field = item.get("field");
                if (field != null && !field.isNull()) {
                    fields.add(field.asString());
                }
            }
        }
        return fields;
    }

    private String eventName(UUID eventId) {
        return jdbc.sql("SELECT name FROM event WHERE id = :id")
                .param("id", eventId)
                .query(String.class)
                .single();
    }
}
