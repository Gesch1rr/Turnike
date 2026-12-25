package com.bilet.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bilet.common.api.SeatConflictException;
import com.bilet.inventory.api.HoldStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.IllegalTransactionStateException;

@Tag("db")
class HoldLifecycleDbIT extends InventoryIntegrationTest {

    @Test
    void INV_10_temizlik_isi_baskasina_gecen_koltuga_dokunmaz() {
        var event = testData.standardEvent();
        var hold1 = testData.activeHold(event, testData.u1(),
                List.of(event.seatId(1), event.seatId(2), event.seatId(3)));
        var u2 = api.asUser(testData.u2().id());

        clock.set(hold1.expiresAt());
        var u2Resp = u2.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(1))));
        assertThat(u2Resp.status()).isEqualTo(201);
        UUID u2HoldId = UUID.fromString(u2Resp.json().get("holdId").asString());

        jobs.run("HoldExpiryJob", hold1.expiresAt());
        jobs.run("HoldExpiryJob", hold1.expiresAt());

        assertThat(holdStatus(hold1.id())).isEqualTo("EXPIRED");
        assertThat(seatStatus(event.seatId(1))).isEqualTo("HELD");
        assertThat(seatHoldId(event.seatId(1))).isEqualTo(u2HoldId);
        assertThat(seatStatus(event.seatId(2))).isEqualTo("AVAILABLE");
        assertThat(seatStatus(event.seatId(3))).isEqualTo("AVAILABLE");
    }

    @Test
    void INV_12_siparise_bagli_koltuk_sureyle_dusmez() {
        var hold = testData.activeHold();
        var event = hold.event();
        UUID orderId = checkoutViaInventoryApi(hold.id(), hold.user().id(), clock.instant());
        var u2 = api.asUser(testData.u2().id());

        Instant afterExpiry = hold.expiresAt().plusMillis(1);
        clock.set(afterExpiry);
        var resp = u2.post("/events/" + event.id() + "/holds", holdBody(List.of(event.seatId(1))));
        assertThat(resp.summary()).isEqualTo("409 SEAT_UNAVAILABLE");

        jobs.run("HoldExpiryJob", afterExpiry);

        assertThat(holdStatus(hold.id())).isEqualTo("CHECKED_OUT");
        assertThat(seatStatus(event.seatId(1))).isEqualTo("HELD");
        assertThat(seatStatus(event.seatId(2))).isEqualTo("HELD");
        int nullExpiry = jdbc.sql("SELECT count(*) FROM event_seat WHERE id = :id AND hold_expires_at IS NULL")
                .param("id", event.seatId(1)).query(Integer.class).single();
        assertThat(nullExpiry).isEqualTo(1);
        String orderStatus = jdbc.sql("SELECT status FROM orders WHERE id = :id")
                .param("id", orderId).query(String.class).single();
        assertThat(orderStatus).isEqualTo("PENDING_PAYMENT");
    }

    @Test
    void GEN_12_hold_expiry_job_50_kayittan_biri_hata_verir() {
        var event = testData.createEvent("Toplu", "Salon",
                clock.instant().plus(Duration.ofDays(30)), clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(29)), 6, "PUBLISHED", 50);
        var users = testData.users(50);
        List<UUID> holdIds = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            holdIds.add(testData.activeHold(event, users.get(i), List.of(event.seatId(i + 1))).id());
        }
        holdIds.sort(UUID::compareTo);
        UUID faultyHold = holdIds.get(16);

        clock.advance(Duration.ofMinutes(11));
        faults.always("seat_hold", "BEFORE UPDATE", "NEW.id = '" + faultyHold + "'");

        jobs.run("HoldExpiryJob", clock.instant());

        int expiredCount = jdbc.sql("SELECT count(*) FROM seat_hold WHERE status = 'EXPIRED'")
                .query(Integer.class).single();
        assertThat(expiredCount).isEqualTo(49);
        assertThat(holdStatus(faultyHold)).isEqualTo("ACTIVE");
        assertThat(metrics.delta("job.failed", "job", "HoldExpiryJob")).isEqualTo(1.0);

        faults.clear();
        jobs.run("HoldExpiryJob", clock.instant());
        assertThat(holdStatus(faultyHold)).isEqualTo("EXPIRED");
        int availableSeats = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id AND status = 'AVAILABLE'")
                .param("id", event.id()).query(Integer.class).single();
        assertThat(availableSeats).isEqualTo(50);
    }

    @Test
    void INV_api_mandatory_ve_durum_gecisleri() {
        var hold = testData.activeHold();
        Instant now = clock.instant();

        assertThatThrownBy(() -> inventoryApi.lockHold(hold.id(), hold.user().id()))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> inventoryApi.bindToOrder(hold.id(), now))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> inventoryApi.markSold(hold.id(), now))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> inventoryApi.releaseHeld(hold.id(), HoldStatus.RELEASED, now))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> inventoryApi.releaseSold(hold.id(), now))
                .isInstanceOf(IllegalTransactionStateException.class);

        tx.executeWithoutResult(s -> inventoryApi.releaseHeld(hold.id(), HoldStatus.RELEASED, now));
        assertThat(holdStatus(hold.id())).isEqualTo("RELEASED");
        assertThat(seatStatus(hold.seatIds().getFirst())).isEqualTo("AVAILABLE");

        var hold2 = testData.activeHold(hold.event(), hold.user(), List.of(hold.event().seatId(3), hold.event().seatId(4)));
        checkoutViaInventoryApi(hold2.id(), hold.user().id(), now);
        jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL, hold_expires_at = NULL WHERE id = :id")
                .param("id", hold.event().seatId(4)).update();
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> inventoryApi.markSold(hold2.id(), now)))
                .isInstanceOf(SeatConflictException.class);
        tx.executeWithoutResult(s -> {
            inventoryApi.releaseHeld(hold2.id(), HoldStatus.RELEASED, now);
            jdbc.sql("UPDATE orders SET status = 'CANCELLED', close_reason = 'SEAT_CONFLICT' WHERE hold_id = :h")
                    .param("h", hold2.id()).update();
        });
    }
}
