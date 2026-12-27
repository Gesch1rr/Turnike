package com.bilet.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.TestFixtures.EventFixture;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

@Tag("http")
class InventoryGateHttpIT extends InventoryGateIntegrationTest {

    @Test
    void INV_06_cevap_kayboldu_ayni_istek_1_saniye_sonra_ayni_rezervasyonu_doner() {
        var event = testData.standardEvent();
        var u1 = api.asUser(testData.u1().id());

        var first = u1.post("/events/" + event.id() + "/holds",
                holdBody(List.of(event.seatId(1), event.seatId(2))));
        assertThat(first.status()).isEqualTo(201);
        UUID holdId = UUID.fromString(first.json().get("holdId").asString());
        Instant expiresAt = Instant.parse(first.json().get("expiresAt").asString());

        clock.advanceKeepingRedis(Duration.ofSeconds(1));
        var retry = u1.post("/events/" + event.id() + "/holds",
                holdBody(List.of(event.seatId(2), event.seatId(1))));
        assertThat(retry.status()).isEqualTo(200);
        assertThat(UUID.fromString(retry.json().get("holdId").asString())).isEqualTo(holdId);
        assertThat(Instant.parse(retry.json().get("expiresAt").asString())).isEqualTo(expiresAt);
        assertThat(retry.json().get("remainingSeconds").asLong()).isEqualTo(599L);
        assertThat(holdCount()).isEqualTo(1);
    }

    @Test
    void INV_13a_rezervasyon_iki_kez_birakilir_ve_kapi_anahtari_silinir() {
        var event = testData.standardEvent();
        var u1 = api.asUser(testData.u1().id());
        var u2 = api.asUser(testData.u2().id());

        var created = u1.post("/events/" + event.id() + "/holds",
                holdBody(List.of(event.seatId(1), event.seatId(2))));
        assertThat(created.status()).isEqualTo(201);
        UUID holdId = UUID.fromString(created.json().get("holdId").asString());
        String key1 = "gate:{" + event.id() + "}:" + event.seatId(1);
        String key2 = "gate:{" + event.id() + "}:" + event.seatId(2);
        assertThat(redis.opsForValue().get(key1)).isNotNull();

        assertThat(u1.delete("/holds/" + holdId).status()).isEqualTo(204);
        assertThat(u1.delete("/holds/" + holdId).status()).isEqualTo(204);

        assertThat(holdStatus(holdId)).isEqualTo("RELEASED");
        assertThat(seatStatus(event.seatId(1))).isEqualTo("AVAILABLE");
        assertThat(seatStatus(event.seatId(2))).isEqualTo("AVAILABLE");
        assertThat(redis.opsForValue().get(key1)).isNull();
        assertThat(redis.opsForValue().get(key2)).isNull();

        assertThat(u2.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(1)))).status())
                .isEqualTo(201);
    }

    @Test
    void INV_20a_bayat_haritada_bos_gorunen_koltuk_409_seat_unavailable_doner() {
        var event = testData.standardEvent();
        var u1 = api.asUser(testData.u1().id());
        var u2 = api.asUser(testData.u2().id());

        var map1 = api.get("/events/" + event.id() + "/seats");
        assertThat(map1.status()).isEqualTo(200);
        assertThat(seatAvailable(map1.json(), event.seatId(1))).isTrue();

        assertThat(u1.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(1)))).status())
                .isEqualTo(201);
        redis.delete("gate:{" + event.id() + "}:" + event.seatId(1));

        var map2 = api.get("/events/" + event.id() + "/seats");
        assertThat(seatAvailable(map2.json(), event.seatId(1))).isTrue();

        var r2 = u2.post("/events/" + event.id() + "/holds",
                holdBody(List.of(event.seatId(1), event.seatId(2))));
        assertThat(r2.summary()).isEqualTo("409 SEAT_UNAVAILABLE");
        assertThat(r2.json().get("seatIds")).hasSize(1);
        assertThat(r2.json().get("seatIds").get(0).asLong()).isEqualTo(event.seatId(1));
        assertThat(seatStatus(event.seatId(2))).isEqualTo("AVAILABLE");

        clock.advance(Duration.ofSeconds(1));
        var map3 = api.get("/events/" + event.id() + "/seats");
        assertThat(seatAvailable(map3.json(), event.seatId(1))).isFalse();
    }

    @Test
    void INV_20b_koltuk_son_5_saniyede_alinmissa_kapi_keser() {
        var event = testData.standardEvent();
        var u1 = api.asUser(testData.u1().id());
        var u2 = api.asUser(testData.u2().id());

        assertThat(u1.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(1)))).status())
                .isEqualTo(201);

        sqlCounter.reset();
        var r2 = u2.post("/events/" + event.id() + "/holds",
                holdBody(List.of(event.seatId(1), event.seatId(2))));
        assertThat(r2.summary()).isEqualTo("409 SEAT_CONTENDED");
        assertThat(r2.header("Retry-After")).isNotNull();
        assertThat(sqlCounter.countContaining("INSERT INTO seat_hold")).isZero();
    }

    @Test
    void INV_27_on_birinci_rezervasyon_istegi_429_rate_limited_doner() {
        var event = testData.standardEvent();
        var u1User = testData.u1();
        var u1 = api.asUser(u1User.id());
        var u2 = api.asUser(testData.u2().id());
        List<Long> seats = List.of(event.seatId(1));

        assertThat(u1.post("/events/" + event.id() + "/holds", holdBody(seats)).status()).isEqualTo(201);
        for (int i = 0; i < 9; i++) {
            assertThat(u1.post("/events/" + event.id() + "/holds", holdBody(seats)).status()).isEqualTo(200);
        }
        var eleventh = u1.post("/events/" + event.id() + "/holds", holdBody(seats));
        assertThat(eleventh.summary()).isEqualTo("429 RATE_LIMITED");
        long retryAfter = Long.parseLong(eleventh.header("Retry-After"));
        assertThat(retryAfter).isBetween(1L, 10L);

        assertThat(u2.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(2)))).status())
                .isEqualTo(201);

        redis.delete("rate:hold:" + u1User.id());
        assertThat(u1.post("/events/" + event.id() + "/holds", holdBody(seats)).status()).isEqualTo(200);
    }

    @Test
    void INV_32a_satis_acilmadan_gelen_istek_redise_ve_transactiona_ulasmaz() {
        var event = eventOpeningIn(Duration.ofMillis(1));
        var u1 = api.asUser(testData.u1().id());
        sqlCounter.reset();

        assertThat(u1.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(1)))).summary())
                .isEqualTo("409 EVENT_NOT_ON_SALE");

        assertThat(sqlCounter.transactions()).isZero();
        assertThat(redis.keys("*")).isEmpty();
        assertThat(holdCount()).isZero();
        assertThat(metrics.delta("hold.created")).isZero();
        assertThat(metrics.delta("hold.rejected", "code", "EVENT_NOT_ON_SALE")).isEqualTo(1.0);
    }

    @Test
    void INV_32b_onbellek_doluyken_acilis_aninda_istek_kabul_edilir() {
        var event = eventOpeningIn(Duration.ofMillis(1));
        var u1 = api.asUser(testData.u1().id());
        var body = holdBody(List.of(event.seatId(1)));

        assertThat(u1.post("/events/" + event.id() + "/holds", body).summary()).isEqualTo("409 EVENT_NOT_ON_SALE");
        clock.advanceKeepingRedis(Duration.ofMillis(2));
        assertThat(u1.post("/events/" + event.id() + "/holds", body).status()).isEqualTo(201);
    }

    @Test
    void INV_32c_onbellek_doluyken_iptal_edilen_etkinlik_409_doner() {
        var event = testData.standardEvent();
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var u1 = api.asUser(testData.u1().id());
        var u2 = api.asUser(testData.u2().id());

        assertThat(u1.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(1)))).status())
                .isEqualTo(201);
        assertThat(admin.post("/admin/events/" + event.id() + "/cancel", null).status()).isEqualTo(200);
        assertThat(u2.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(2)))).summary())
                .isEqualTo("409 EVENT_NOT_ON_SALE");
    }

    @Test
    void INV_32d_taslak_onbellege_girmez_yayinlaninca_istek_hemen_kabul_edilir() {
        var event = testData.draftEvent(1);
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var u1 = api.asUser(testData.u1().id());
        var body = holdBody(List.of(event.seatId(1)));

        assertThat(u1.post("/events/" + event.id() + "/holds", body).summary()).isEqualTo("404 NOT_FOUND");
        assertThat(admin.post("/admin/events/" + event.id() + "/publish", null).status()).isEqualTo(200);
        assertThat(u1.post("/events/" + event.id() + "/holds", body).status()).isEqualTo(201);
    }

    private EventFixture eventOpeningIn(Duration delay) {
        Instant t0 = clock.instant();
        return testData.createEvent("Acilacak Etkinlik", "Salon", t0.plus(Duration.ofDays(2)),
                t0.plus(delay), t0.plus(Duration.ofDays(1)), 6, "PUBLISHED", 1);
    }

    private static boolean seatAvailable(JsonNode root, long seatId) {
        for (JsonNode s : root.get("seats")) {
            if (s.get("id").asLong() == seatId) {
                return s.get("available").asBoolean();
            }
        }
        throw new AssertionError("Seat not found: " + seatId);
    }
}
