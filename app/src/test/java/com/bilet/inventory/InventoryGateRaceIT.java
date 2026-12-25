package com.bilet.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.common.api.Role;
import com.bilet.support.ApiClient;
import com.bilet.support.RaceRunner;
import com.bilet.support.RowLock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Tag("yaris")
class InventoryGateRaceIT extends InventoryGateIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(InventoryGateRaceIT.class);

    @Test
    void INV_01b_ayni_koltuga_1000_istek_kapi_acik() throws Exception {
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
            sqlCounter.reset();
            AtomicReference<UUID> winnerHold = new AtomicReference<>();
            Map<String, Integer> counts = RaceRunner.race(1_000, i -> {
                var r = clients.get(i).post("/events/" + event.id() + "/holds", holdBody(List.of(seat1)));
                if (r.status() == 201) {
                    winnerHold.set(UUID.fromString(r.json().get("holdId").asString()));
                }
                return r.summary();
            });

            int inserts = sqlCounter.countContaining("INSERT INTO seat_hold");
            log.info("INV-01b run={} counts={} seat_hold_inserts={}", run, counts, inserts);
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
    void INV_19b_kapi_suresi_dolan_iki_kullanici_veritabaninda_bulusur() {
        var event = testData.standardEvent();
        var u1User = testData.u1();
        var u2User = testData.u2();
        var u1 = api.withToken(api.signToken(u1User.id(), Role.USER));
        var u2 = api.withToken(api.signToken(u2User.id(), Role.USER));
        long seat1 = event.seatId(1);
        String gateKey = "gate:{" + event.id() + "}:" + seat1;

        try (RowLock lock = rowLock()) {
            lock.lockForUpdate("app_user", u1User.id());
            CompletableFuture<ApiClient.ApiResponse> u1Future = CompletableFuture.supplyAsync(
                    () -> u1.post("/events/" + event.id() + "/holds", holdBody(List.of(seat1))));
            lock.awaitBlocked(1);

            redis.delete(gateKey);
            var u2Resp = u2.post("/events/" + event.id() + "/holds", holdBody(List.of(seat1)));
            assertThat(u2Resp.status()).isEqualTo(201);
            UUID u2HoldId = UUID.fromString(u2Resp.json().get("holdId").asString());

            lock.rollback();
            var u1Resp = u1Future.join();

            assertThat(u1Resp.summary()).isEqualTo("409 SEAT_UNAVAILABLE");
            assertThat(seatHoldId(seat1)).isEqualTo(u2HoldId);
            assertThat(redis.opsForValue().get(gateKey)).isEqualTo(u2User.id().toString());
        }
    }
}
