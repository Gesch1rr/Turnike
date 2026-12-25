package com.bilet.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.RowLock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

@Tag("db")
class InventoryDbIT extends InventoryIntegrationTest {

    @Test
    void INV_03b_kisa_sure_kilitli_koltuk_yeniden_denenir() {
        var event = testData.standardEvent();
        var u1 = api.asUser(testData.u1().id());
        sqlCounter.reset();

        try (RowLock lock = rowLock()) {
            lock.lock("event_seat", event.seatId(1));
            sqlCounter.onSqlState("55P03", lock::rollback);

            var resp = u1.post("/events/" + event.id() + "/holds",
                    holdBody(List.of(event.seatId(1), event.seatId(2))));
            assertThat(resp.status()).isEqualTo(201);
        }
        assertThat(sqlCounter.sqlStateCount("55P03")).isBetween(1, 3);
    }

    @Test
    void INV_03c_koltuk_kilidi_acilmiyor_409_seat_contended() {
        var event = testData.standardEvent();
        var u1 = api.asUser(testData.u1().id());
        sqlCounter.reset();

        try (RowLock lock = rowLock()) {
            lock.lock("event_seat", event.seatId(1));
            var resp = u1.post("/events/" + event.id() + "/holds",
                    holdBody(List.of(event.seatId(1), event.seatId(2))));
            assertThat(resp.summary()).isEqualTo("409 SEAT_CONTENDED");
            assertThat(resp.header("Retry-After")).isNotNull();
        }
        assertThat(sqlCounter.sqlStateCount("55P03")).isEqualTo(4);
        assertThat(holdCount()).isZero();
        assertThat(seatStatus(event.seatId(2))).isEqualTo("AVAILABLE");
    }

    @Test
    void INV_05b_siparise_baglanmis_koltuklar_yeniden_istenir() {
        var order = testData.pendingOrder();
        var u1 = api.asUser(order.userId());

        var resp = u1.post("/events/" + order.eventId() + "/holds", holdBody(order.hold().seatIds()));
        assertThat(resp.summary()).isEqualTo("409 ACTIVE_HOLD_EXISTS");
        assertThat(resp.json().get("holdId").asString()).isEqualTo(order.holdId().toString());
        assertThat(holdStatus(order.holdId())).isEqualTo("CHECKED_OUT");
    }

    @Test
    void INV_07b_kisi_basi_limit_siniri() {
        var event = testData.standardEvent();
        var u1User = testData.u1();
        var hold = testData.activeHold(event, u1User,
                List.of(event.seatId(1), event.seatId(2), event.seatId(3), event.seatId(4)));
        testData.paidOrder(testData.pendingOrder(hold));
        var u1 = api.asUser(u1User.id());

        var over = u1.post("/events/" + event.id() + "/holds",
                holdBody(List.of(event.seatId(5), event.seatId(6), event.seatId(7))));
        assertThat(over.summary()).isEqualTo("409 SEAT_LIMIT_EXCEEDED");
        assertThat(seatStatus(event.seatId(5))).isEqualTo("AVAILABLE");
        assertThat(seatStatus(event.seatId(6))).isEqualTo("AVAILABLE");
        assertThat(seatStatus(event.seatId(7))).isEqualTo("AVAILABLE");

        var ok = u1.post("/events/" + event.id() + "/holds",
                holdBody(List.of(event.seatId(5), event.seatId(6))));
        assertThat(ok.status()).isEqualTo(201);
    }

    @Test
    void INV_08a_suresi_dolmus_koltuk_temizlik_isi_calismadan_alinir() {
        var hold = testData.activeHold();
        var event = hold.event();
        var u1 = api.asUser(hold.user().id());
        var u2 = api.asUser(testData.u2().id());

        clock.set(hold.expiresAt().minusMillis(1));
        var before = u2.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(1))));
        assertThat(before.summary()).isEqualTo("409 SEAT_UNAVAILABLE");

        clock.set(hold.expiresAt());
        var map = api.get("/events/" + event.id() + "/seats");
        assertThat(map.status()).isEqualTo(200);
        assertThat(seatAvailable(map.json(), event.seatId(1))).isTrue();
        assertThat(seatAvailable(map.json(), event.seatId(2))).isTrue();

        var after = u2.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(1))));
        assertThat(after.status()).isEqualTo(201);
        UUID u2HoldId = UUID.fromString(after.json().get("holdId").asString());
        assertThat(seatHoldId(event.seatId(1))).isEqualTo(u2HoldId);

        var u1View = u1.get("/holds/" + hold.id());
        assertThat(u1View.status()).isEqualTo(200);
        assertThat(u1View.json().get("status").asString()).isEqualTo("EXPIRED");
        assertThat(holdStatus(hold.id())).isEqualTo("ACTIVE");
    }

    @Test
    void INV_09_kullanicinin_kendi_suresi_dolmus_rezervasyonu_engellemez() {
        var hold = testData.activeHold();
        var event = hold.event();
        var u1 = api.asUser(hold.user().id());

        clock.set(hold.expiresAt());
        var resp = u1.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(5))));
        assertThat(resp.status()).isEqualTo(201);
        assertThat(resp.json().get("holdId").asString()).isNotEqualTo(hold.id().toString());
        assertThat(holdStatus(hold.id())).isEqualTo("EXPIRED");
        assertThat(seatStatus(event.seatId(1))).isEqualTo("AVAILABLE");
        assertThat(seatStatus(event.seatId(2))).isEqualTo("AVAILABLE");
        assertThat(seatStatus(event.seatId(5))).isEqualTo("HELD");
    }

    @Test
    void INV_15_baska_etkinligin_koltugu_422_doner() {
        var e1 = testData.standardEvent();
        var e2 = testData.standardEvent();
        var u1 = api.asUser(testData.u1().id());

        var r1 = u1.post("/events/" + e1.id() + "/holds", holdBody(List.of(e1.seatId(1), e2.seatId(1))));
        assertThat(r1.summary()).isEqualTo("422 SEAT_NOT_IN_EVENT");

        var r2 = u1.post("/events/" + e1.id() + "/holds", holdBody(List.of(e1.seatId(1), 999_999L)));
        assertThat(r2.summary()).isEqualTo("422 SEAT_NOT_IN_EVENT");

        assertThat(seatStatus(e1.seatId(1))).isEqualTo("AVAILABLE");
        assertThat(seatStatus(e2.seatId(1))).isEqualTo("AVAILABLE");
        assertThat(holdCount()).isZero();
    }

    @Test
    void INV_22_satis_rezervasyondan_sonra_kapanir() {
        Instant t0 = clock.instant();
        var event = testData.createEvent("Kapanan Etkinlik", "Salon",
                t0.plus(Duration.ofDays(1)), t0.minus(Duration.ofMinutes(1)), t0.plus(Duration.ofMinutes(3)),
                6, "PUBLISHED", 12);
        var u1User = testData.u1();
        var u1 = api.asUser(u1User.id());
        var u2 = api.asUser(testData.u2().id());

        var r1 = u1.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(1), event.seatId(2))));
        assertThat(r1.status()).isEqualTo(201);
        UUID holdId = UUID.fromString(r1.json().get("holdId").asString());

        clock.advance(Duration.ofMinutes(4));
        assertThat(u2.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(5)))).summary())
                .isEqualTo("409 EVENT_NOT_ON_SALE");

        checkoutViaInventoryApi(holdId, u1User.id(), clock.instant());
        assertThat(holdStatus(holdId)).isEqualTo("CHECKED_OUT");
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
