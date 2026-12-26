package com.bilet.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@Tag("http")
class InventoryHttpIT extends InventoryIntegrationTest {

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void INV_13b_siparise_bagli_rezervasyon_birakilmaz() {
        var event = testData.standardEvent();
        var pending = testData.pendingOrder(testData.activeHold(event, testData.u1(),
                List.of(event.seatId(1), event.seatId(2))));
        var paid = testData.paidOrder(testData.pendingOrder(testData.activeHold(event, testData.u2(),
                List.of(event.seatId(3), event.seatId(4)))));

        var r1 = api.asUser(pending.userId()).delete("/holds/" + pending.holdId());
        var r2 = api.asUser(paid.userId()).delete("/holds/" + paid.holdId());

        assertThat(r1.summary()).isEqualTo("409 HOLD_IN_CHECKOUT");
        assertThat(r2.summary()).isEqualTo("409 HOLD_IN_CHECKOUT");
        assertThat(holdStatus(pending.holdId())).isEqualTo("CHECKED_OUT");
        assertThat(holdStatus(paid.holdId())).isEqualTo("CONSUMED");
        assertThat(seatStatus(event.seatId(1))).isEqualTo("HELD");
        assertThat(seatStatus(event.seatId(3))).isEqualTo("SOLD");
    }

    @Test
    void INV_14_gecersiz_koltuk_listesi_veritabanina_gitmeden_400_doner() {
        var event = testData.standardEvent();
        var u1 = api.asUser(testData.u1().id());
        sqlCounter.reset();

        assertThat(u1.post("/events/" + event.id() + "/holds", holdBody(List.of())).summary())
                .isEqualTo("400 VALIDATION_FAILED");
        assertThat(u1.post("/events/" + event.id() + "/holds",
                holdBody(List.of(event.seatId(1), event.seatId(1)))).summary())
                .isEqualTo("400 VALIDATION_FAILED");
        assertThat(u1.post("/events/" + event.id() + "/holds",
                holdBody(event.seatIds().subList(0, 11))).summary())
                .isEqualTo("400 VALIDATION_FAILED");
        assertThat(sqlCounter.queries()).isEmpty();

        assertThat(u1.post("/events/" + event.id() + "/holds",
                holdBody(event.seatIds().subList(0, 7))).summary())
                .isEqualTo("409 SEAT_LIMIT_EXCEEDED");
        assertThat(holdCount()).isZero();
        assertThat(seatStatus(event.seatId(1))).isEqualTo("AVAILABLE");
    }

    @Test
    void INV_28_kalan_sure_sunucuda_hesaplanir() {
        var event = testData.standardEvent();
        var u1 = api.asUser(testData.u1().id());
        Instant t0 = clock.instant();
        Instant expectedExpiry = t0.plus(Duration.ofMinutes(10));

        var created = u1.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(1))));
        assertThat(created.status()).isEqualTo(201);
        UUID holdId = UUID.fromString(created.json().get("holdId").asString());

        assertHoldTiming(u1.get("/holds/" + holdId), expectedExpiry, 600L, "ACTIVE");

        clock.set(t0.plusSeconds(61));
        assertHoldTiming(u1.get("/holds/" + holdId), expectedExpiry, 539L, "ACTIVE");

        clock.set(t0.plus(Duration.ofMinutes(10)));
        assertHoldTiming(u1.get("/holds/" + holdId), expectedExpiry, 0L, "EXPIRED");

        clock.set(t0.plus(Duration.ofMinutes(11)));
        assertHoldTiming(u1.get("/holds/" + holdId), expectedExpiry, 0L, "EXPIRED");
    }

    @Test
    void GEN_10_baskasinin_rezervasyonu_404_doner_ve_icerik_sizdirmaz() {
        var hold = testData.activeHold();
        var u2 = api.asUser(testData.u2().id());
        UUID missing = UUID.randomUUID();

        var getOther = u2.get("/holds/" + hold.id());
        var getMissing = u2.get("/holds/" + missing);
        assertThat(getOther.summary()).isEqualTo("404 NOT_FOUND");
        assertThat(getMissing.summary()).isEqualTo("404 NOT_FOUND");
        assertThat(withoutInstance(getOther.json())).isEqualTo(withoutInstance(getMissing.json()));

        var delOther = u2.delete("/holds/" + hold.id());
        var delMissing = u2.delete("/holds/" + missing);
        assertThat(delOther.summary()).isEqualTo("404 NOT_FOUND");
        assertThat(delMissing.summary()).isEqualTo("404 NOT_FOUND");
        assertThat(withoutInstance(delOther.json())).isEqualTo(withoutInstance(delMissing.json()));

        assertThat(holdStatus(hold.id())).isEqualTo("ACTIVE");
    }

    @Test
    void CAT_03_yayinlanmis_ve_iptal_etkinlige_koltuk_plani_yuklenmez() {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var published = testData.standardEvent();
        var cancelled = testData.standardEvent();
        jdbc.sql("UPDATE event SET status = 'CANCELLED', cancelled_at = :now WHERE id = :id")
                .param("now", ts(clock.instant())).param("id", cancelled.id()).update();

        var body = Map.of("seats", List.of(
                Map.of("section", "Z", "row", "1", "number", 1, "priceMinor", 10_000L, "blocked", false)));
        assertThat(admin.post("/admin/events/" + published.id() + "/seats", body).summary())
                .isEqualTo("409 EVENT_NOT_EDITABLE");
        assertThat(admin.post("/admin/events/" + cancelled.id() + "/seats", body).summary())
                .isEqualTo("409 EVENT_NOT_EDITABLE");

        int pubCount = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id")
                .param("id", published.id()).query(Integer.class).single();
        assertThat(pubCount).isEqualTo(12);
    }

    @Test
    void CAT_05_draft_etkinlik_disaridan_gorunmez() {
        var draft = testData.draftEvent(12);
        var u1 = api.asUser(testData.u1().id());

        assertThat(api.get("/events/" + draft.id() + "/seats").summary()).isEqualTo("404 NOT_FOUND");
        assertThat(u1.post("/events/" + draft.id() + "/holds", holdBody(List.of(draft.seatId(1)))).summary())
                .isEqualTo("404 NOT_FOUND");
    }

    @Test
    void INV_20c_harita_cevabi_alanlari_ve_dolu_koltugu_json_olarak_doner() {
        var event = testData.createEvent("Harita", "Salon", clock.instant().plus(Duration.ofDays(30)),
                clock.instant().minus(Duration.ofDays(1)), clock.instant().plus(Duration.ofDays(29)), 6, "PUBLISHED", 2);
        var u1 = api.asUser(testData.u1().id());
        assertThat(u1.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(2)))).status())
                .isEqualTo(201);

        var map = api.get("/events/" + event.id() + "/seats");

        assertThat(map.status()).isEqualTo(200);
        assertThat(map.header("Content-Type")).isEqualTo("application/json");
        assertThat(map.body()).isEqualTo("""
                {"seats":[\
                {"id":%d,"section":"A","row":"1","number":1,"priceMinor":10000,"available":true},\
                {"id":%d,"section":"A","row":"1","number":2,"priceMinor":10000,"available":false}]}"""
                .formatted(event.seatId(1), event.seatId(2)));
    }

    @Test
    void CAT_08b_satis_penceresi_uctan_sinir_degerleri() {
        var event = testData.standardEvent();
        var users = testData.users(4);
        var createdTimer = meterRegistry.get("hold.duration").tag("outcome", "created").timer();
        var rejectedTimer = meterRegistry.get("hold.duration").tag("outcome", "rejected").timer();
        long createdBefore = createdTimer.count();
        long rejectedBefore = rejectedTimer.count();

        clock.set(event.salesOpenAt().minusMillis(1));
        assertThat(api.asUser(users.get(0).id())
                .post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(1)))).summary())
                .isEqualTo("409 EVENT_NOT_ON_SALE");

        clock.set(event.salesOpenAt());
        assertThat(api.asUser(users.get(1).id())
                .post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(2)))).status())
                .isEqualTo(201);

        clock.set(event.salesCloseAt().minusMillis(1));
        assertThat(api.asUser(users.get(2).id())
                .post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(3)))).status())
                .isEqualTo(201);

        clock.set(event.salesCloseAt());
        assertThat(api.asUser(users.get(3).id())
                .post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(4)))).summary())
                .isEqualTo("409 EVENT_NOT_ON_SALE");

        assertThat(holdCount()).isEqualTo(2);
        assertThat(createdTimer.count() - createdBefore).isEqualTo(2L);
        assertThat(rejectedTimer.count() - rejectedBefore).isEqualTo(2L);
    }

    private static void assertHoldTiming(
            com.bilet.support.ApiClient.ApiResponse resp,
            Instant expectedExpiry,
            long expectedRemaining,
            String expectedStatus) {
        assertThat(resp.status()).isEqualTo(200);
        assertThat(Instant.parse(resp.json().get("expiresAt").asString())).isEqualTo(expectedExpiry);
        assertThat(resp.json().get("remainingSeconds").asLong()).isEqualTo(expectedRemaining);
        assertThat(resp.json().get("status").asString()).isEqualTo(expectedStatus);
    }

    private static JsonNode withoutInstance(JsonNode node) {
        ObjectNode copy = ((ObjectNode) node).deepCopy();
        copy.remove("instance");
        return copy;
    }
}
