package com.bilet.ticketing;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import com.bilet.support.IntegrationTest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("http")
class TicketingHttpIT extends IntegrationTest {

    @Test
    void TIC_02b_kod_loga_ve_adrese_dusmez() {
        var admin = testData.admin("admin-tic2b@test.local");
        var paid = testData.paidOrder();
        logs.setLevel("com.bilet", Level.DEBUG);

        var ticketsResp = api.asUser(paid.userId()).get("/orders/" + paid.orderId() + "/tickets");
        assertThat(ticketsResp.status()).isEqualTo(200);
        String code1 = ticketsResp.json().get("tickets").get(0).get("code").asString();
        String code2 = ticketsResp.json().get("tickets").get(1).get("code").asString();

        clock.set(paid.order().hold().event().startsAt().minus(Duration.ofHours(1)));
        var checkIn = api.asAdmin(admin.id()).post("/admin/tickets/check-in",
                Map.of("eventId", paid.eventId().toString(), "code", code1));
        assertThat(checkIn.status()).isEqualTo(200);

        assertThat(logs.contains(code1)).isFalse();
        assertThat(logs.contains(code2)).isFalse();
        List<String> payloads = jdbc.sql("SELECT payload::text FROM outbox_event").query(String.class).list();
        for (String payload : payloads) {
            assertThat(payload).doesNotContain(code1).doesNotContain(code2);
        }
    }

    @Test
    void TIC_04_iptal_edilmis_ve_yanlis_etkinlik_bileti() {
        var admin = testData.admin("admin-tic4@test.local");
        var e1 = testData.standardEvent();
        var e2 = testData.standardEvent();
        var u1 = testData.u1();
        var u2 = testData.u2();

        var cancelledOrder = testData.paidOrder(testData.pendingOrder(testData.activeHold(e1, u1, List.of(e1.seatId(1)))));
        String voidCode = cancelledOrder.ticketCodes().getFirst();
        assertThat(api.asUser(u1.id()).post("/orders/" + cancelledOrder.orderId() + "/cancel",
                Map.of("expectedStatus", "PAID")).status()).isEqualTo(200);
        jdbc.sql("""
                INSERT INTO refund (id, attempt_id, order_id, reason, amount_minor, status, try_count, next_try_at, created_at, updated_at)
                VALUES (:id, :attemptId, :orderId, 'USER_CANCELLED', 10000, 'SUCCEEDED', 1, now(), now(), now())
                """)
                .param("id", java.util.UUID.randomUUID())
                .param("attemptId", cancelledOrder.attemptId())
                .param("orderId", cancelledOrder.orderId())
                .update();
        jdbc.sql("UPDATE orders SET status = 'REFUNDED' WHERE id = :id")
                .param("id", cancelledOrder.orderId()).update();

        var validOrder = testData.paidOrder(testData.pendingOrder(testData.activeHold(e1, u2, List.of(e1.seatId(2)))));
        String validCode = validOrder.ticketCodes().getFirst();

        clock.set(e1.startsAt().minus(Duration.ofHours(1)));
        var adminClient = api.asAdmin(admin.id());

        var voidResp = adminClient.post("/admin/tickets/check-in",
                Map.of("eventId", e1.id().toString(), "code", voidCode));
        assertThat(voidResp.summary()).isEqualTo("409 TICKET_VOID");

        var wrongEventResp = adminClient.post("/admin/tickets/check-in",
                Map.of("eventId", e2.id().toString(), "code", validCode));
        assertThat(wrongEventResp.summary()).isEqualTo("409 WRONG_EVENT");

        var missingResp = adminClient.post("/admin/tickets/check-in",
                Map.of("eventId", e1.id().toString(), "code", "AAAAAAAAAAAAAAAAAAAAAAAAAA"));
        assertThat(missingResp.summary()).isEqualTo("404 NOT_FOUND");

        var status = jdbc.sql("SELECT status FROM ticket WHERE code = :code")
                .param("code", validCode).query(String.class).single();
        assertThat(status).isEqualTo("VALID");
        assertThat(jdbc.sql("SELECT used_at IS NULL FROM ticket WHERE code = :code")
                .param("code", validCode).query(Boolean.class).single()).isTrue();
    }

    @Test
    void TIC_07_odenmemis_siparisin_biletleri_bos_liste_doner() {
        var pending = testData.pendingOrder();

        var resp = api.asUser(pending.userId()).get("/orders/" + pending.id() + "/tickets");
        assertThat(resp.status()).isEqualTo(200);
        assertThat(resp.json().get("tickets").isArray()).isTrue();
        assertThat(resp.json().get("tickets").size()).isZero();
    }
}
