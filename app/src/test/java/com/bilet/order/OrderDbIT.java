package com.bilet.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.order.api.RefundReason;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("db")
class OrderDbIT extends OrderTestSupport {

    @Test
    void ORD_02_suresi_dolmus_ve_birakilmis_rezervasyon() {
        var event = testData.standardEvent();
        var u1 = testData.user("o2-u1@test.local");
        var u2 = testData.user("o2-u2@test.local");
        var u3 = testData.user("o2-u3@test.local");
        var u4 = testData.user("o2-u4@test.local");

        var h1 = testData.activeHold(event, u1, List.of(event.seatId(1)));
        var h2 = testData.activeHold(event, u2, List.of(event.seatId(2)));
        var h3 = testData.activeHold(event, u3, List.of(event.seatId(3)));
        var h4 = testData.activeHold(event, u4, List.of(event.seatId(4)));
        assertThat(api.asUser(u4.id()).delete("/holds/" + h4.id()).status()).isEqualTo(204);

        Instant boundary = h1.expiresAt();
        clock.set(boundary.minusMillis(1));
        assertThat(api.asUser(u1.id()).post("/orders", createOrderBody(h1.id())).status()).isEqualTo(201);

        clock.set(boundary);
        assertThat(api.asUser(u2.id()).post("/orders", createOrderBody(h2.id())).summary()).isEqualTo("409 HOLD_EXPIRED");

        clock.set(boundary.plusMillis(1));
        assertThat(api.asUser(u3.id()).post("/orders", createOrderBody(h3.id())).summary()).isEqualTo("409 HOLD_EXPIRED");

        assertThat(api.asUser(u4.id()).post("/orders", createOrderBody(h4.id())).summary()).isEqualTo("409 HOLD_EXPIRED");

        assertThat(jdbc.sql("SELECT count(*) FROM orders").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void ORD_03b_sure_bir_kez_uzar() {
        var event = testData.standardEvent();
        var u1 = testData.u1();
        Instant t0 = clock.instant();
        var hold = testData.activeHold(event, u1, List.of(event.seatId(1), event.seatId(2)));

        clock.set(t0.plusSeconds(590));
        var first = api.asUser(u1.id()).post("/orders", createOrderBody(hold.id()));
        assertThat(first.status()).isEqualTo(201);
        UUID orderId = UUID.fromString(first.json().get("orderId").asString());
        Instant expectedDeadline = t0.plusSeconds(890);
        assertThat(Instant.parse(first.json().get("paymentDeadline").asString())).isEqualTo(expectedDeadline);

        clock.set(t0.plusSeconds(700));
        var second = api.asUser(u1.id()).post("/orders", createOrderBody(hold.id()));
        assertThat(second.status()).isEqualTo(200);
        assertThat(UUID.fromString(second.json().get("orderId").asString())).isEqualTo(orderId);
        assertThat(Instant.parse(second.json().get("paymentDeadline").asString())).isEqualTo(expectedDeadline);
        Instant dbDeadline = jdbc.sql("SELECT payment_deadline FROM orders WHERE id = :id")
                .param("id", orderId)
                .query((rs, rn) -> rs.getTimestamp("payment_deadline").toInstant())
                .single();
        assertThat(dbDeadline).isEqualTo(expectedDeadline);
    }

    @Test
    void ORD_04b_fiyat_ve_koltuk_adi_kopyalanir() {
        var order = testData.pendingOrder();
        jdbc.sql("UPDATE event_seat SET price_minor = 99999 WHERE event_id = :eventId")
                .param("eventId", order.eventId())
                .update();

        var resp = api.asUser(order.userId()).get("/orders/" + order.id());
        assertThat(resp.status()).isEqualTo(200);
        assertThat(resp.json().get("totalMinor").asLong()).isEqualTo(20_000L);
        var items = resp.json().get("items");
        assertThat(items.size()).isEqualTo(2);
        assertThat(items.get(0).get("seatLabel").asString()).isEqualTo("A / 1 / 1");
        assertThat(items.get(0).get("priceMinor").asLong()).isEqualTo(10_000L);
        assertThat(items.get(1).get("seatLabel").asString()).isEqualTo("A / 1 / 2");
        assertThat(items.get(1).get("priceMinor").asLong()).isEqualTo(10_000L);
    }

    @Test
    void ORD_05_kapanmis_siparisin_rezervasyonuyla_yeni_istek() {
        var event = testData.standardEvent();
        var u1 = testData.user("o5-u1@test.local");
        var u2 = testData.user("o5-u2@test.local");
        var u3 = testData.user("o5-u3@test.local");
        var u4 = testData.user("o5-u4@test.local");

        var oCancelled = testData.pendingOrder(testData.activeHold(event, u1, List.of(event.seatId(1))));
        assertThat(api.asUser(u1.id()).post("/orders/" + oCancelled.id() + "/cancel", cancelBody("PENDING_PAYMENT")).status())
                .isEqualTo(200);

        var oExpired = testData.pendingOrder(testData.activeHold(event, u2, List.of(event.seatId(2))));
        txTemplate.executeWithoutResult(s -> orderPaymentApi.expire(oExpired.id(), clock.instant()));

        var oPaid = testData.paidOrder(testData.pendingOrder(testData.activeHold(event, u3, List.of(event.seatId(3)))));

        var oRefunded = testData.paidOrder(testData.pendingOrder(testData.activeHold(event, u4, List.of(event.seatId(4)))));
        assertThat(api.asUser(u4.id()).post("/orders/" + oRefunded.orderId() + "/cancel", cancelBody("PAID")).status())
                .isEqualTo(200);
        txTemplate.executeWithoutResult(s -> {
            insertRefundSql(oRefunded.attemptId(), oRefunded.orderId(), RefundReason.USER_CANCELLED, oRefunded.order().totalMinor(), clock.instant());
            jdbc.sql("UPDATE refund SET status = 'SUCCEEDED' WHERE attempt_id = :id").param("id", oRefunded.attemptId()).update();
            orderPaymentApi.markRefunded(oRefunded.orderId(), oRefunded.attemptId(), clock.instant());
        });

        List<String> seatsBefore = snapshotEventSeats(event.id());

        var r1 = api.asUser(u1.id()).post("/orders", createOrderBody(oCancelled.holdId()));
        var r2 = api.asUser(u2.id()).post("/orders", createOrderBody(oExpired.holdId()));
        var r3 = api.asUser(u3.id()).post("/orders", createOrderBody(oPaid.holdId()));
        var r4 = api.asUser(u4.id()).post("/orders", createOrderBody(oRefunded.holdId()));

        assertThat(r1.status()).isEqualTo(200);
        assertThat(r1.json().get("orderId").asString()).isEqualTo(oCancelled.id().toString());
        assertThat(r1.json().get("status").asString()).isEqualTo("CANCELLED");

        assertThat(r2.status()).isEqualTo(200);
        assertThat(r2.json().get("orderId").asString()).isEqualTo(oExpired.id().toString());
        assertThat(r2.json().get("status").asString()).isEqualTo("EXPIRED");

        assertThat(r3.status()).isEqualTo(200);
        assertThat(r3.json().get("orderId").asString()).isEqualTo(oPaid.orderId().toString());
        assertThat(r3.json().get("status").asString()).isEqualTo("PAID");

        assertThat(r4.status()).isEqualTo(200);
        assertThat(r4.json().get("orderId").asString()).isEqualTo(oRefunded.orderId().toString());
        assertThat(r4.json().get("status").asString()).isEqualTo("REFUNDED");

        assertThat(jdbc.sql("SELECT count(*) FROM orders").query(Integer.class).single()).isEqualTo(4);
        assertThat(snapshotEventSeats(event.id())).isEqualTo(seatsBefore);
    }

    private List<String> snapshotEventSeats(UUID eventId) {
        return jdbc.sql("""
                SELECT id || '|' || status || '|' || coalesce(hold_id::text, '') || '|'
                       || coalesce(owner_user_id::text, '') || '|' || coalesce(hold_expires_at::text, '')
                FROM event_seat
                WHERE event_id = :eventId
                ORDER BY id ASC
                """)
                .param("eventId", eventId)
                .query(String.class)
                .list();
    }
}
