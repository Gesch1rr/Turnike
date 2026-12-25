package com.bilet.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.common.api.Role;
import com.bilet.support.ApiClient;
import com.bilet.support.RaceRunner;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Tag("yaris")
class InventoryContentionRaceIT extends InventoryIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(InventoryContentionRaceIT.class);

    @Test
    void INV_01a_ayni_koltuga_1000_istek() throws Exception {
        var event = testData.standardEvent();
        var users = testData.users(1_000);
        List<ApiClient> clients = users.stream()
                .map(u -> api.withToken(api.signToken(u.id(), Role.USER)))
                .toList();
        long seat1 = event.seatId(1);
        int runs = 10 * raceScale();

        for (int run = 0; run < runs; run++) {
            if (run > 0) {
                resetEventSeats(event.id());
            }
            AtomicReference<UUID> winnerHold = new AtomicReference<>();
            Map<String, Integer> counts = RaceRunner.race(1_000, i -> {
                var r = clients.get(i).post("/events/" + event.id() + "/holds", holdBody(List.of(seat1)));
                if (r.status() == 201) {
                    winnerHold.set(UUID.fromString(r.json().get("holdId").asString()));
                }
                return r.summary();
            });

            assertThat(counts.keySet()).noneMatch(k -> k.startsWith("!!") || k.startsWith("5"));
            assertThat(counts.getOrDefault("201", 0)).isEqualTo(1);
            int rejected = counts.getOrDefault("409 SEAT_UNAVAILABLE", 0)
                    + counts.getOrDefault("409 SEAT_CONTENDED", 0);
            assertThat(rejected).isEqualTo(999);
            assertThat(seatStatus(seat1)).isEqualTo("HELD");
            assertThat(seatHoldId(seat1)).isEqualTo(winnerHold.get());
            assertThat(holdCount()).isEqualTo(1);
        }
    }

    @Test
    void INV_02a_kesisen_koltuk_listeleri() throws Exception {
        var event = testData.standardEvent();
        var u1 = api.withToken(api.signToken(testData.u1().id(), Role.USER));
        var u2 = api.withToken(api.signToken(testData.u2().id(), Role.USER));
        List<Long> list1 = List.of(event.seatId(1), event.seatId(2), event.seatId(3));
        List<Long> list2 = List.of(event.seatId(3), event.seatId(4));
        int tours = 500 * raceScale();

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                resetEventSeats(event.id());
            }
            Map<String, Integer> counts = RaceRunner.race(2, i -> {
                var client = i == 0 ? u1 : u2;
                var seats = i == 0 ? list1 : list2;
                return client.post("/events/" + event.id() + "/holds", holdBody(seats)).summary();
            });

            assertThat(counts.keySet()).noneMatch(k -> k.startsWith("!!") || k.startsWith("5"));
            assertThat(counts.getOrDefault("201", 0)).isEqualTo(1);
            int lost = counts.getOrDefault("409 SEAT_UNAVAILABLE", 0)
                    + counts.getOrDefault("409 SEAT_CONTENDED", 0);
            assertThat(lost).isEqualTo(1);
            assertThat(holdCount()).isEqualTo(1);
            int held = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id AND status = 'HELD'")
                    .param("id", event.id()).query(Integer.class).single();
            int expected = jdbc.sql("SELECT seat_count FROM seat_hold WHERE event_id = :id")
                    .param("id", event.id()).query(Integer.class).single();
            assertThat(held).isEqualTo(expected);
        }
    }

    @Test
    void INV_03a_ayni_koltuklar_ters_sirada_deadlock_olmaz() throws Exception {
        var event = testData.standardEvent();
        var u1 = api.withToken(api.signToken(testData.u1().id(), Role.USER));
        var u2 = api.withToken(api.signToken(testData.u2().id(), Role.USER));
        List<Long> forward = List.of(
                event.seatId(1), event.seatId(2), event.seatId(3),
                event.seatId(4), event.seatId(5), event.seatId(6));
        List<Long> reverse = List.of(
                event.seatId(6), event.seatId(5), event.seatId(4),
                event.seatId(3), event.seatId(2), event.seatId(1));
        int tours = 500 * raceScale();
        sqlCounter.reset();

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                resetEventSeats(event.id());
            }
            Map<String, Integer> counts = RaceRunner.race(2, i -> {
                var client = i == 0 ? u1 : u2;
                var seats = i == 0 ? forward : reverse;
                return client.post("/events/" + event.id() + "/holds", holdBody(seats)).summary();
            });

            assertThat(counts.keySet()).noneMatch(k -> k.startsWith("!!") || k.startsWith("5"));
            assertThat(counts.getOrDefault("201", 0)).isEqualTo(1);
            int held = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id AND status = 'HELD'")
                    .param("id", event.id()).query(Integer.class).single();
            assertThat(held).isEqualTo(6);
        }
        assertThat(sqlCounter.sqlStateCount("40P01")).isZero();
    }

    @Test
    @Tag("INV-03")
    void INV_02b_12_kullanici_6_koltuk_rastgele_listeler() throws Exception {
        long seed = System.nanoTime();
        log.info("INV-02b seed={}", seed);
        Random random = new Random(seed);
        var t0 = clock.instant();
        var event = testData.createEvent("Yaris", "Salon",
                t0.plus(Duration.ofDays(366)), t0.minus(Duration.ofDays(1)), t0.plus(Duration.ofDays(365)),
                6, "PUBLISHED", 6);
        var users = testData.users(12);
        int tours = 40 * raceScale();
        sqlCounter.reset();

        for (int t = 0; t < tours; t++) {
            clock.advance(Duration.ofMinutes(11));
            List<List<Long>> requests = new ArrayList<>(12);
            for (int u = 0; u < 12; u++) {
                List<Long> shuffled = new ArrayList<>(event.seatIds());
                Collections.shuffle(shuffled, random);
                int count = 1 + random.nextInt(4);
                requests.add(List.copyOf(shuffled.subList(0, count)));
            }
            Map<String, Integer> counts = RaceRunner.race(12, i -> api.asUser(users.get(i).id())
                    .post("/events/" + event.id() + "/holds", holdBody(requests.get(i)))
                    .summary());

            assertThat(counts.keySet())
                    .as("seed=%d tour=%d counts=%s", seed, t, counts)
                    .noneMatch(k -> k.startsWith("!!") || k.startsWith("5"));

            int mismatched = jdbc.sql("""
                    SELECT count(*) FROM (
                        SELECT h.id
                        FROM seat_hold h
                        LEFT JOIN event_seat s ON s.hold_id = h.id AND s.status = 'HELD'
                        WHERE h.status = 'ACTIVE' AND h.expires_at > :now
                        GROUP BY h.id, h.seat_count
                        HAVING count(s.id) <> h.seat_count
                    ) x
                    """)
                    .param("now", ts(clock.instant()))
                    .query(Integer.class)
                    .single();
            assertThat(mismatched).as("seed=%d tour=%d", seed, t).isZero();
        }
        assertThat(sqlCounter.sqlStateCount("40P01")).as("seed=%d", seed).isZero();
    }

    @Test
    void INV_21_harita_onbellegi_bosken_1000_istek_tek_sorgu_atar() throws Exception {
        var event = testData.standardEvent();
        sqlCounter.reset();

        Map<String, Integer> counts = RaceRunner.race(1_000, i -> {
            var r = api.get("/events/" + event.id() + "/seats");
            return r.status() + ":" + r.json().get("seats").size();
        });

        assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of("200:12", 1_000));
        assertThat(sqlCounter.countContaining("FROM event_seat")).isEqualTo(1);
        assertThat(sqlCounter.countContaining("FROM event WHERE")).isEqualTo(1);
    }
}
