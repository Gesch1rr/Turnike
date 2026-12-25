package com.bilet.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient;
import com.bilet.support.RaceRunner;
import com.bilet.support.RowLock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("yaris")
class HoldExpiryRaceIT extends InventoryIntegrationTest {

    @Test
    void INV_08b_temizlik_isi_calisirken_ayni_koltuklar_istenir() throws Exception {
        var event = testData.createEvent("Temizlik", "Salon",
                clock.instant().plus(Duration.ofDays(366)), clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(365)), 6, "PUBLISHED", 45);
        var oldUsers = testData.users(15);
        var newUsers = testData.users(15);
        int tours = 25 * raceScale();

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                resetEventSeats(event.id());
            }
            Instant base = clock.instant();
            for (int i = 0; i < 15; i++) {
                testData.activeHold(event, oldUsers.get(i), List.of(
                        event.seatId(3 * i + 1), event.seatId(3 * i + 2), event.seatId(3 * i + 3)));
            }
            Instant expiry = base.plus(Duration.ofMinutes(10));
            clock.set(expiry);

            Map<String, Integer> counts = RaceRunner.race(16, i -> {
                if (i == 0) {
                    jobs.run("HoldExpiryJob", expiry);
                    return "JOB";
                }
                int u = i - 1;
                List<Long> triple = List.of(
                        event.seatId(3 * u + 1), event.seatId(3 * u + 2), event.seatId(3 * u + 3));
                return api.asUser(newUsers.get(u).id())
                        .post("/events/" + event.id() + "/holds", holdBody(triple))
                        .summary();
            });

            assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of("JOB", 1, "201", 15));
            int held = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id AND status = 'HELD'")
                    .param("id", event.id()).query(Integer.class).single();
            assertThat(held).isEqualTo(45);
        }
    }

    @Test
    void INV_23_etkinlik_iptali_ile_rezervasyon_ayni_anda() throws Exception {
        var users = testData.users(10);
        int tours = 20 * raceScale();

        for (int t = 0; t < tours; t++) {
            var event = testData.standardEvent();
            clock.advance(Duration.ZERO);

            Map<String, Integer> counts = RaceRunner.race(11, i -> {
                if (i == 10) {
                    jdbc.sql("UPDATE event SET status = 'CANCELLED', cancelled_at = :now WHERE id = :id")
                            .param("now", ts(clock.instant())).param("id", event.id()).update();
                    return "CANCELLED";
                }
                return api.asUser(users.get(i).id())
                        .post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(i + 1))))
                        .summary();
            });

            assertThat(counts.keySet()).noneMatch(k -> k.startsWith("!!") || k.startsWith("5"));
            assertThat(counts.get("CANCELLED")).isEqualTo(1);
            assertThat(api.asUser(users.get(0).id())
                    .post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(12)))).summary())
                    .isEqualTo("409 EVENT_NOT_ON_SALE");

            clock.advance(Duration.ofMinutes(10));
            jobs.run("HoldExpiryJob", clock.instant());
            int available = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id AND status = 'AVAILABLE'")
                    .param("id", event.id()).query(Integer.class).single();
            assertThat(available).isEqualTo(12);
        }
    }

    @Test
    void GEN_11a_hold_expiry_job_iki_instance_ayni_anda() throws Exception {
        var event = testData.createEvent("Toplu", "Salon",
                clock.instant().plus(Duration.ofDays(30)), clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(29)), 6, "PUBLISHED", 200);
        var users = testData.users(200);
        for (int i = 0; i < 200; i++) {
            testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1)));
        }
        clock.advance(Duration.ofMinutes(11));
        Instant now = clock.instant();

        Map<String, Integer> counts = RaceRunner.race(2, i -> {
            jobs.run("HoldExpiryJob", now);
            return "OK";
        });

        assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of("OK", 2));
        int expired = jdbc.sql("SELECT count(*) FROM seat_hold WHERE status = 'EXPIRED'")
                .query(Integer.class).single();
        int available = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id AND status = 'AVAILABLE'")
                .param("id", event.id()).query(Integer.class).single();
        assertThat(expired).isEqualTo(200);
        assertThat(available).isEqualTo(200);
    }

    @Test
    void CAT_10a_yayin_once_biter_koltuk_plani_gec_kalir() {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var draft = testData.draftEvent(12);
        List<Map<String, Object>> plan = new ArrayList<>(500);
        for (int i = 1; i <= 500; i++) {
            plan.add(Map.of("section", "P", "row", "1", "number", i, "priceMinor", 10_000L, "blocked", false));
        }

        try (RowLock lock = rowLock()) {
            lock.execute("UPDATE event SET status = 'PUBLISHED', published_at = now() WHERE id = ?", draft.id());
            CompletableFuture<ApiClient.ApiResponse> upload = CompletableFuture.supplyAsync(
                    () -> admin.post("/admin/events/" + draft.id() + "/seats", Map.of("seats", plan)));
            lock.awaitBlocked(1);
            lock.commit();
            var resp = upload.join();
            assertThat(resp.summary()).isEqualTo("409 EVENT_NOT_EDITABLE");
        }
        int count = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id")
                .param("id", draft.id()).query(Integer.class).single();
        assertThat(count).isEqualTo(12);
    }
}
