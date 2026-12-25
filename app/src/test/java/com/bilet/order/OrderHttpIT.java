package com.bilet.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.RowLock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

@Tag("http")
class OrderHttpIT extends OrderTestSupport {

    @Test
    void GEN_10_baskasinin_siparisi_ve_bileti_404_doner() {
        var u1 = testData.u1();
        var u2 = testData.u2();
        var e1 = testData.standardEvent();
        var e2 = testData.standardEvent();
        var e3 = testData.standardEvent();

        var hold = testData.activeHold(e1, u1, List.of(e1.seatId(1)));
        var pending = testData.pendingOrder(testData.activeHold(e2, u1, List.of(e2.seatId(1))));
        var paid = testData.paidOrder(testData.pendingOrder(testData.activeHold(e3, u1, List.of(e3.seatId(1)))));

        UUID missing = UUID.randomUUID();
        var u2Client = api.asUser(u2.id());

        var postOther = u2Client.post("/orders", createOrderBody(hold.id()));
        var postMissing = u2Client.post("/orders", createOrderBody(missing));
        assertSameNotFound(postOther.status(), postOther.json(), postMissing.status(), postMissing.json());

        var getOther = u2Client.get("/orders/" + pending.id());
        var getMissing = u2Client.get("/orders/" + missing);
        assertSameNotFound(getOther.status(), getOther.json(), getMissing.status(), getMissing.json());

        var cancelOther = u2Client.post("/orders/" + pending.id() + "/cancel", cancelBody("PENDING_PAYMENT"));
        var cancelMissing = u2Client.post("/orders/" + missing + "/cancel", cancelBody("PENDING_PAYMENT"));
        assertSameNotFound(cancelOther.status(), cancelOther.json(), cancelMissing.status(), cancelMissing.json());

        var ticketsOther = u2Client.get("/orders/" + paid.orderId() + "/tickets");
        var ticketsMissing = u2Client.get("/orders/" + missing + "/tickets");
        assertSameNotFound(ticketsOther.status(), ticketsOther.json(), ticketsMissing.status(), ticketsMissing.json());

        assertThat(orderStatus(pending.id())).isEqualTo("PENDING_PAYMENT");
        assertThat(orderStatus(paid.orderId())).isEqualTo("PAID");
    }

    @Test
    void baskasinin_kilitli_siparisini_iptal_beklemeden_404_doner() {
        var pending = testData.pendingOrder();
        var u2 = testData.u2();

        try (RowLock lock = rowLock()) {
            lock.lock("orders", pending.id());
            sqlCounter.reset();

            var resp = api.asUser(u2.id())
                    .post("/orders/" + pending.id() + "/cancel", cancelBody("PENDING_PAYMENT"));

            assertThat(resp.summary()).isEqualTo("404 NOT_FOUND");
            assertThat(sqlCounter.sqlStateCount("55P03")).isZero();
            assertThat(lock.blockedSessions()).isZero();
        }
        assertThat(orderStatus(pending.id())).isEqualTo("PENDING_PAYMENT");
    }

    @Test
    void siparis_listesi_sayfalama_ve_dogrulama() {
        var u1 = testData.u1();
        var u2 = testData.u2();
        Instant t0 = clock.instant();
        List<UUID> sameTimeIds = new ArrayList<>();
        UUID t3OrderId = null;
        UUID t4OrderId = null;

        for (int i = 0; i < 5; i++) {
            clock.set(t0.plusSeconds(i < 3 ? 0 : i));
            var ev = testData.standardEvent();
            var ord = testData.pendingOrder(testData.activeHold(ev, u1, List.of(ev.seatId(1))));
            if (i < 3) {
                sameTimeIds.add(ord.id());
            } else if (i == 3) {
                t3OrderId = ord.id();
            } else {
                t4OrderId = ord.id();
            }
        }
        sameTimeIds.sort(Comparator.comparing(UUID::toString));
        List<UUID> expectedIds = new ArrayList<>(5);
        expectedIds.add(t4OrderId);
        expectedIds.add(t3OrderId);
        expectedIds.addAll(sameTimeIds);

        var u2Ev = testData.standardEvent();
        testData.pendingOrder(testData.activeHold(u2Ev, u2, List.of(u2Ev.seatId(1))));

        List<UUID> seen = new ArrayList<>();
        String cursor = null;
        while (true) {
            String path = cursor == null ? "/orders?limit=2" : "/orders?limit=2&cursor=" + cursor;
            var resp = api.asUser(u1.id()).get(path);
            assertThat(resp.status()).isEqualTo(200);
            for (JsonNode item : resp.json().get("items")) {
                seen.add(UUID.fromString(item.get("orderId").asString()));
            }
            JsonNode next = resp.json().get("nextCursor");
            if (next == null || next.isNull()) {
                break;
            }
            cursor = next.asString();
        }

        assertThat(seen).containsExactlyElementsOf(expectedIds);
        assertThat(api.asUser(u1.id()).get("/orders?limit=0").summary()).isEqualTo("400 VALIDATION_FAILED");
        assertThat(api.asUser(u1.id()).get("/orders?limit=101").summary()).isEqualTo("400 VALIDATION_FAILED");
        assertThat(api.asUser(u1.id()).get("/orders?cursor=bozuk").summary()).isEqualTo("400 VALIDATION_FAILED");
        assertThat(api.asUser(u1.id()).post("/orders", Map.of()).summary()).isEqualTo("400 VALIDATION_FAILED");
    }

    private static void assertSameNotFound(int s1, JsonNode j1, int s2, JsonNode j2) {
        assertThat(s1).isEqualTo(404);
        assertThat(s2).isEqualTo(404);
        assertThat(j1.get("code").asString()).isEqualTo("NOT_FOUND");
        assertThat(withoutInstance(j1)).isEqualTo(withoutInstance(j2));
    }

    private static Map<String, Object> withoutInstance(JsonNode node) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (String field : node.propertyNames()) {
            if (!"instance".equals(field)) {
                map.put(field, node.get(field));
            }
        }
        return map;
    }
}
