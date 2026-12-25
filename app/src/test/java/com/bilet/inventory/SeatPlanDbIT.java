package com.bilet.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bilet.catalog.api.PublishGuard;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

@Tag("db")
class SeatPlanDbIT extends InventoryIntegrationTest {

    @Autowired
    private PublishGuard publishGuard;

    @Test
    void INV_24_blocked_koltuk_alinamaz_ve_haritada_kapali_gorunur() {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var u1 = api.asUser(testData.u1().id());
        var draft = testData.draftEvent(0);

        var seats = List.of(
                seat("A", "1", 1, 10_000L, false),
                seat("A", "1", 2, 10_000L, false),
                seat("A", "1", 3, 10_000L, true));
        assertThat(admin.post("/admin/events/" + draft.id() + "/seats", Map.of("seats", seats)).status()).isEqualTo(201);
        jdbc.sql("UPDATE event SET status = 'PUBLISHED', published_at = :now WHERE id = :id")
                .param("now", ts(clock.instant())).param("id", draft.id()).update();

        List<Long> ids = jdbc.sql("SELECT id FROM event_seat WHERE event_id = :id ORDER BY seat_number")
                .param("id", draft.id()).query(Long.class).list();
        long seat2 = ids.get(1);
        long seat3 = ids.get(2);

        var r1 = u1.post("/events/" + draft.id() + "/holds", holdBody(List.of(seat3)));
        assertThat(r1.summary()).isEqualTo("409 SEAT_UNAVAILABLE");
        assertThat(r1.json().get("seatIds")).hasSize(1);
        assertThat(r1.json().get("seatIds").get(0).asLong()).isEqualTo(seat3);

        var r2 = u1.post("/events/" + draft.id() + "/holds", holdBody(List.of(seat2, seat3)));
        assertThat(r2.summary()).isEqualTo("409 SEAT_UNAVAILABLE");
        assertThat(r2.json().get("seatIds")).hasSize(1);
        assertThat(r2.json().get("seatIds").get(0).asLong()).isEqualTo(seat3);
        assertThat(seatStatus(seat2)).isEqualTo("AVAILABLE");

        var map = api.get("/events/" + draft.id() + "/seats");
        assertThat(map.status()).isEqualTo(200);
        JsonNode seat3Node = findSeat(map.json().get("seats"), seat3);
        assertThat(seat3Node.get("available").asBoolean()).isFalse();
    }

    @Test
    void INV_25_bozuk_koltuk_plani_422_doner_ve_hic_satir_yazmaz() {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var draft = testData.draftEvent(0);

        var seats = List.of(
                seat("A", "1", 1, 10_000L, false),
                seat("A", "1", 2, 10_000L, false),
                seat("A", "1", 1, 10_000L, false),
                seat("A", "1", 3, 10_000L, false),
                seat("A", "1", 4, 0L, false));

        var resp = admin.post("/admin/events/" + draft.id() + "/seats", Map.of("seats", seats));
        assertThat(resp.summary()).isEqualTo("422 SEAT_PLAN_INVALID");
        JsonNode errors = resp.json().get("errors");
        assertThat(errors).hasSize(2);
        List<String> fields = new ArrayList<>();
        errors.forEach(e -> fields.add(e.get("field").asString()));
        assertThat(fields).anyMatch(f -> f.startsWith("seats[2]"));
        assertThat(fields).anyMatch(f -> f.startsWith("seats[4]"));
        int count = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id")
                .param("id", draft.id()).query(Integer.class).single();
        assertThat(count).isZero();
    }

    @Test
    void INV_26_20000_koltukluk_plan_tek_transaction_ve_10_saniye_altinda() {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var draft = testData.draftEvent(0);

        List<Map<String, Object>> seats = new ArrayList<>(20_000);
        for (int sec = 1; sec <= 10; sec++) {
            for (int row = 1; row <= 40; row++) {
                for (int num = 1; num <= 50; num++) {
                    seats.add(seat("S" + sec, "R" + row, num, 10_000L, false));
                }
            }
        }

        long startNanos = System.nanoTime();
        var resp = admin.post("/admin/events/" + draft.id() + "/seats", Map.of("seats", seats));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);

        assertThat(resp.status()).isEqualTo(201);
        assertThat(resp.json().get("seatCount").asInt()).isEqualTo(20_000);
        assertThat(elapsed).isLessThan(Duration.ofSeconds(10));

        int total = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id")
                .param("id", draft.id()).query(Integer.class).single();
        int distinctXmin = jdbc.sql("SELECT count(DISTINCT xmin::text) FROM event_seat WHERE event_id = :id")
                .param("id", draft.id()).query(Integer.class).single();
        assertThat(total).isEqualTo(20_000);
        assertThat(distinctXmin).isEqualTo(1);
    }

    @Test
    void INV_29_koltuk_plani_ikinci_kez_yuklenir_ve_bozuk_plan_eskisini_korur() {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var draft = testData.draftEvent(12);

        var replacement = List.of(
                seat("A", "1", 7, 15_000L, false),
                seat("B", "1", 1, 15_000L, false),
                seat("B", "1", 2, 15_000L, false),
                seat("B", "1", 3, 15_000L, false),
                seat("B", "1", 4, 15_000L, false));
        var r1 = admin.post("/admin/events/" + draft.id() + "/seats", Map.of("seats", replacement));
        assertThat(r1.status()).isEqualTo(201);
        assertThat(r1.json().get("seatCount").asInt()).isEqualTo(5);

        int count = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id")
                .param("id", draft.id()).query(Integer.class).single();
        assertThat(count).isEqualTo(5);

        var invalid = List.of(seat("C", "1", 1, 0L, false));
        var r2 = admin.post("/admin/events/" + draft.id() + "/seats", Map.of("seats", invalid));
        assertThat(r2.summary()).isEqualTo("422 SEAT_PLAN_INVALID");

        int afterInvalid = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id")
                .param("id", draft.id()).query(Integer.class).single();
        assertThat(afterInvalid).isEqualTo(5);

        publishGuard.check(draft.id());
    }

    @Test
    void CAT_02_publish_guard_koltuksuz_etkinligi_reddeder() {
        var emptyDraft = testData.draftEvent(0);
        assertThatThrownBy(() -> publishGuard.check(emptyDraft.id()))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).code())
                .isEqualTo(ErrorCode.EVENT_HAS_NO_SEATS);

        var filledDraft = testData.draftEvent(1);
        publishGuard.check(filledDraft.id());
    }

    private static Map<String, Object> seat(String section, String row, int number, long priceMinor, boolean blocked) {
        return Map.of(
                "section", section,
                "row", row,
                "number", number,
                "priceMinor", priceMinor,
                "blocked", blocked);
    }

    private static JsonNode findSeat(JsonNode seats, long seatId) {
        for (JsonNode s : seats) {
            if (s.get("id").asLong() == seatId) {
                return s;
            }
        }
        throw new AssertionError("Seat not found: " + seatId);
    }
}
