package com.bilet.inventory.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.inventory.InventoryGateIntegrationTest;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@Tag("db")
class InventoryGateDbIT extends InventoryGateIntegrationTest {

    @Autowired
    private SeatGate seatGate;

    @Test
    void INV_17_kapiyi_alan_uygulama_olur_ve_anahtar_5_saniyede_duser() {
        var event = testData.standardEvent();
        var u1 = testData.u1();
        var u2 = api.asUser(testData.u2().id());
        long seat1 = event.seatId(1);
        String key = "gate:{" + event.id() + "}:" + seat1;

        assertThat(seatGate.acquire(event.id(), List.of(seat1), u1.id())).isTrue();
        Long pttl = redis.getExpire(key, TimeUnit.MILLISECONDS);
        assertThat(pttl).isNotNull().isBetween(1L, 5_000L);

        var blocked = u2.post("/events/" + event.id() + "/holds", holdBody(List.of(seat1)));
        assertThat(blocked.summary()).isEqualTo("409 SEAT_CONTENDED");
        assertThat(blocked.header("Retry-After")).isNotNull();

        Awaitility.await()
                .atMost(Duration.ofSeconds(6))
                .pollInterval(Duration.ofMillis(100))
                .until(() -> redis.opsForValue().get(key) == null);

        var ok = u2.post("/events/" + event.id() + "/holds", holdBody(List.of(seat1)));
        assertThat(ok.status()).isEqualTo(201);
    }

    @Test
    void INV_18_kapi_alindi_transaction_geri_alindi_anahtar_silinir() {
        var event = testData.standardEvent();
        var u1User = testData.u1();
        var hold = testData.activeHold(event, u1User,
                List.of(event.seatId(1), event.seatId(2), event.seatId(3), event.seatId(4)));
        testData.paidOrder(testData.pendingOrder(hold));

        var u1 = api.asUser(u1User.id());
        var u2 = api.asUser(testData.u2().id());

        var failed = u1.post("/events/" + event.id() + "/holds",
                holdBody(List.of(event.seatId(7), event.seatId(8), event.seatId(9))));
        assertThat(failed.summary()).isEqualTo("409 SEAT_LIMIT_EXCEEDED");

        assertThat(redis.opsForValue().get("gate:{" + event.id() + "}:" + event.seatId(7))).isNull();
        assertThat(redis.opsForValue().get("gate:{" + event.id() + "}:" + event.seatId(8))).isNull();
        assertThat(redis.opsForValue().get("gate:{" + event.id() + "}:" + event.seatId(9))).isNull();

        var ok = u2.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(7))));
        assertThat(ok.status()).isEqualTo(201);
    }

    @Test
    void INV_19a_gec_kalan_temizlik_baskasinin_anahtarini_silmez() {
        var event = testData.standardEvent();
        var u1 = testData.u1();
        var u2 = testData.u2();
        long seat1 = event.seatId(1);
        String key = "gate:{" + event.id() + "}:" + seat1;

        assertThat(seatGate.acquire(event.id(), List.of(seat1), u1.id())).isTrue();
        redis.delete(key);
        assertThat(seatGate.acquire(event.id(), List.of(seat1), u2.id())).isTrue();

        seatGate.release(event.id(), List.of(seat1), u1.id());

        assertThat(redis.opsForValue().get(key)).isEqualTo(u2.id().toString());
    }
}
