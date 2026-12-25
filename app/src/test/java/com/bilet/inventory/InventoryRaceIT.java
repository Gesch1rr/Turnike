package com.bilet.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.Role;
import com.bilet.support.RaceRunner;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("yaris")
class InventoryRaceIT extends InventoryIntegrationTest {

    @Test
    void INV_04_cift_tiklama_tek_rezervasyon_doner() throws Exception {
        var event = testData.standardEvent();
        var u1 = api.withToken(api.signToken(testData.u1().id(), Role.USER));
        List<Long> seats = List.of(event.seatId(1), event.seatId(2));
        int tours = 40 * raceScale();

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                resetEventSeats(event.id());
            }
            Instant expectedExpiry = clock.instant().plus(Duration.ofMinutes(10));
            Set<String> holdIds = ConcurrentHashMap.newKeySet();
            Set<Instant> expiries = ConcurrentHashMap.newKeySet();

            Map<String, Integer> counts = RaceRunner.race(8, i -> {
                var r = u1.post("/events/" + event.id() + "/holds", holdBody(seats));
                if (r.status() == 200 || r.status() == 201) {
                    holdIds.add(r.json().get("holdId").asString());
                    expiries.add(Instant.parse(r.json().get("expiresAt").asString()));
                }
                return r.summary();
            });

            assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of("201", 1, "200", 7));
            assertThat(holdIds).hasSize(1);
            assertThat(expiries).containsExactly(expectedExpiry);
            assertThat(holdCount()).isEqualTo(1);
        }
    }

    @Test
    void INV_05a_ayni_kullanici_iki_farkli_liste_ister() throws Exception {
        var event = testData.standardEvent();
        var u1 = api.withToken(api.signToken(testData.u1().id(), Role.USER));
        List<Long> listA = List.of(event.seatId(1), event.seatId(2), event.seatId(3));
        List<Long> listB = List.of(event.seatId(4), event.seatId(5), event.seatId(6));
        int tours = 40 * raceScale();

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                resetEventSeats(event.id());
            }
            String[] wonHold = new String[1];
            String[] conflictHold = new String[1];

            Map<String, Integer> counts = RaceRunner.race(2, i -> {
                var r = u1.post("/events/" + event.id() + "/holds", holdBody(i == 0 ? listA : listB));
                if (r.status() == 201) {
                    wonHold[0] = r.json().get("holdId").asString();
                } else if ("ACTIVE_HOLD_EXISTS".equals(r.code())) {
                    conflictHold[0] = r.json().get("holdId").asString();
                }
                return r.summary();
            });

            assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of("201", 1, "409 ACTIVE_HOLD_EXISTS", 1));
            assertThat(conflictHold[0]).isEqualTo(wonHold[0]);
            int held = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id AND status = 'HELD'")
                    .param("id", event.id()).query(Integer.class).single();
            assertThat(held).isEqualTo(3);
        }
    }

    @Test
    void INV_11_surenin_bittigi_anda_siparis_ile_yeni_rezervasyon() throws Exception {
        var event = testData.standardEvent();
        var u1User = testData.u1();
        var u2User = testData.u2();
        Instant t0 = clock.instant();
        List<Long> seats = List.of(event.seatId(1), event.seatId(2));
        int tours = 100 * raceScale();
        int orderWins = 0;
        int holdWins = 0;

        for (int t = 0; t < tours; t++) {
            if (t > 0) {
                jdbc.sql("DELETE FROM order_item").update();
                jdbc.sql("DELETE FROM orders").update();
                resetEventSeats(event.id());
                clock.set(t0);
            }
            var hold = testData.activeHold(event, u1User, seats);
            Instant boundary = hold.expiresAt();
            clock.set(boundary);
            var u2 = api.asUser(u2User.id());
            long delayNanos = ThreadLocalRandom.current().nextLong(0, 8_000_000L);

            Map<String, Integer> counts = RaceRunner.race(2, i -> {
                if (i == 0) {
                    LockSupport.parkNanos(delayNanos);
                    try {
                        checkoutViaInventoryApi(hold.id(), u1User.id(), boundary.minusMillis(500));
                        return "ORDER";
                    } catch (ApiException ex) {
                        return ex.code().name();
                    }
                }
                return u2.withDrift(Duration.ofMillis(500))
                        .post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(1))))
                        .summary();
            });

            assertThat(counts.keySet()).noneMatch(k -> k.startsWith("!!") || k.startsWith("5"));
            boolean orderWon = counts.getOrDefault("ORDER", 0) == 1;
            boolean holdWon = counts.getOrDefault("201", 0) == 1;
            assertThat(orderWon ^ holdWon).as("tour=%d counts=%s", t, counts).isTrue();
            if (orderWon) {
                orderWins++;
                assertThat(holdStatus(hold.id())).isEqualTo("CHECKED_OUT");
                assertThat(counts.getOrDefault("409 SEAT_UNAVAILABLE", 0)
                        + counts.getOrDefault("409 SEAT_CONTENDED", 0)).isEqualTo(1);
            } else {
                holdWins++;
                assertThat(holdStatus(hold.id())).isNotEqualTo("CHECKED_OUT");
                assertThat(counts.getOrDefault(ErrorCode.HOLD_EXPIRED.name(), 0)).isEqualTo(1);
            }
        }
        assertThat(orderWins).isGreaterThan(0);
        assertThat(holdWins).isGreaterThan(0);
    }
}
