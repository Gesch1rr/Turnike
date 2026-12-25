package com.bilet.catalog.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventStatus;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.support.IntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import tools.jackson.databind.JsonNode;

@Tag("db")
class CatalogDbIT extends IntegrationTest {

    @Autowired
    private CatalogApi catalogApi;

    @Test
    void CAT_02_koltuksuz_etkinlik_yayinlanmaz() {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var draft = testData.draftEvent(0);

        var first = admin.post("/admin/events/" + draft.id() + "/publish", null);
        assertThat(first.summary()).isEqualTo("409 EVENT_HAS_NO_SEATS");
        var before = jdbc.sql("SELECT status, published_at FROM event WHERE id = :id")
                .param("id", draft.id())
                .query((rs, n) -> new Object[] {rs.getString("status"), rs.getObject("published_at")})
                .single();
        assertThat(before[0]).isEqualTo("DRAFT");
        assertThat(before[1]).isNull();

        jdbc.sql("INSERT INTO event_seat (event_id, section, row_label, seat_number, price_minor, status) "
                        + "VALUES (:id, 'A', '1', 1, 10000, 'AVAILABLE')")
                .param("id", draft.id())
                .update();

        var second = admin.post("/admin/events/" + draft.id() + "/publish", null);
        assertThat(second.status()).isEqualTo(200);
        assertThat(second.json().get("status").asString()).isEqualTo("PUBLISHED");
        var after = jdbc.sql("SELECT status, published_at FROM event WHERE id = :id")
                .param("id", draft.id())
                .query((rs, n) -> new Object[] {rs.getString("status"), rs.getObject("published_at")})
                .single();
        assertThat(after[0]).isEqualTo("PUBLISHED");
        assertThat(after[1]).isNotNull();
    }

    @Test
    void CAT_04b_draft_ve_iptal_edilmis_etkinlik() {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var draft = testData.draftEvent(12);

        var cancel = admin.post("/admin/events/" + draft.id() + "/cancel", null);
        assertThat(cancel.status()).isEqualTo(200);
        assertThat(cancel.json().get("status").asString()).isEqualTo("CANCELLED");
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_event").query(Integer.class).single()).isZero();

        var publish = admin.post("/admin/events/" + draft.id() + "/publish", null);
        assertThat(publish.summary()).isEqualTo("409 EVENT_NOT_EDITABLE");
        String status = jdbc.sql("SELECT status FROM event WHERE id = :id")
                .param("id", draft.id())
                .query(String.class)
                .single();
        assertThat(status).isEqualTo("CANCELLED");
    }

    @Test
    void CAT_08b_catalog_api_satis_penceresi_ve_onbelleksiz_okuma() {
        var event = testData.standardEvent();
        Instant open = event.salesOpenAt();
        Instant close = event.salesCloseAt();

        assertThatThrownBy(() -> catalogApi.requireOnSale(event.id(), open.minusMillis(1)))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).code())
                .isEqualTo(ErrorCode.EVENT_NOT_ON_SALE);
        assertThat(catalogApi.requireOnSale(event.id(), open).status()).isEqualTo(EventStatus.PUBLISHED);
        assertThat(catalogApi.requireOnSale(event.id(), close.minusMillis(1)).status()).isEqualTo(EventStatus.PUBLISHED);
        assertThatThrownBy(() -> catalogApi.requireOnSale(event.id(), close))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).code())
                .isEqualTo(ErrorCode.EVENT_NOT_ON_SALE);

        jdbc.sql("UPDATE event SET status = 'CANCELLED' WHERE id = :id").param("id", event.id()).update();
        assertThat(catalogApi.get(event.id()).status()).isEqualTo(EventStatus.CANCELLED);
        assertThatThrownBy(() -> catalogApi.requireOnSale(event.id(), open))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).code())
                .isEqualTo(ErrorCode.EVENT_NOT_ON_SALE);

        var draft = testData.draftEvent(1);
        assertThatThrownBy(() -> catalogApi.requireOnSale(draft.id(), clock.instant()))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).code())
                .isEqualTo(ErrorCode.NOT_FOUND);
        assertThatThrownBy(() -> catalogApi.lockDraft(draft.id()))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void CAT_09_ayni_anda_baslayan_etkinliklerde_sayfalama() {
        Instant t0 = clock.instant();
        Instant sameStart = t0.plus(Duration.ofDays(10))
                .truncatedTo(java.time.temporal.ChronoUnit.MILLIS)
                .plusNanos(500_000);
        Instant nextMicro = sameStart.plusNanos(1_000);
        Instant open = t0.minus(Duration.ofDays(1));
        Instant close = sameStart.minus(Duration.ofHours(1));

        List<UUID> expected = new ArrayList<>();
        List<UUID> firstGroup = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            firstGroup.add(testData.createEvent("E-" + i, "Salon", sameStart, open, close, 6, "PUBLISHED", 1).id());
        }
        firstGroup.sort(Comparator.comparing(UUID::toString));
        expected.addAll(firstGroup);

        List<UUID> secondGroup = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            secondGroup.add(testData.createEvent("M-" + i, "Salon", nextMicro, open, close, 6, "PUBLISHED", 1).id());
        }
        secondGroup.sort(Comparator.comparing(UUID::toString));
        expected.addAll(secondGroup);

        testData.createEvent("Draft", "Salon", sameStart, open, close, 6, "DRAFT", 1);
        testData.createEvent("Cancelled", "Salon", sameStart, open, close, 6, "CANCELLED", 1);
        testData.createEvent("Started", "Salon", t0.minusSeconds(1), open, t0.minusSeconds(2), 6, "PUBLISHED", 1);

        List<UUID> seen = new ArrayList<>();
        String cursor = null;
        int page = 0;
        do {
            if (page == 1) {
                testData.createEvent("Earlier", "Salon", t0.plus(Duration.ofDays(1)), open,
                        t0.plus(Duration.ofHours(12)), 6, "PUBLISHED", 1);
            }
            String path = cursor == null ? "/events?limit=10" : "/events?limit=10&cursor=" + cursor;
            var resp = api.anonymous().get(path);
            assertThat(resp.status()).isEqualTo(200);
            JsonNode json = resp.json();
            for (JsonNode item : json.get("items")) {
                seen.add(UUID.fromString(item.get("id").asString()));
            }
            JsonNode next = json.get("nextCursor");
            cursor = (next == null || next.isNull()) ? null : next.asString();
            page++;
            assertThat(page).isLessThanOrEqualTo(10);
        } while (cursor != null);

        assertThat(seen).containsExactlyElementsOf(expected);
    }
}
