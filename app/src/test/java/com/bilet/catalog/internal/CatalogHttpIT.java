package com.bilet.catalog.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("http")
class CatalogHttpIT extends IntegrationTest {

    @Test
    void CAT_01_gecersiz_tarih_siralari() {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        Instant t0 = clock.instant();
        Instant futureStart = t0.plus(Duration.ofDays(10));

        assertThat(admin.post("/admin/events", eventBody(futureStart, t0.plus(Duration.ofDays(2)), t0.plus(Duration.ofDays(1)), 6))
                .summary()).isEqualTo("400 VALIDATION_FAILED");
        assertThat(admin.post("/admin/events", eventBody(futureStart, t0.plus(Duration.ofDays(1)), t0.plus(Duration.ofDays(1)), 6))
                .summary()).isEqualTo("400 VALIDATION_FAILED");
        assertThat(admin.post("/admin/events", eventBody(futureStart, t0.plus(Duration.ofDays(1)), futureStart.plusSeconds(1), 6))
                .summary()).isEqualTo("400 VALIDATION_FAILED");
        assertThat(admin.post("/admin/events", eventBody(t0.minusSeconds(1), t0.minusSeconds(10), t0.minusSeconds(2), 6))
                .summary()).isEqualTo("400 VALIDATION_FAILED");
        assertThat(admin.post("/admin/events", eventBody(futureStart, t0.plus(Duration.ofDays(1)), futureStart, 0))
                .summary()).isEqualTo("400 VALIDATION_FAILED");
        assertThat(admin.post("/admin/events", eventBody(futureStart, t0.plus(Duration.ofDays(1)), futureStart, 11))
                .summary()).isEqualTo("400 VALIDATION_FAILED");
        assertThat(jdbc.sql("SELECT count(*) FROM event").query(Integer.class).single()).isZero();

        var valid = admin.post("/admin/events", eventBody(futureStart, t0.plus(Duration.ofDays(1)), futureStart, 6));
        assertThat(valid.status()).isEqualTo(201);
        assertThat(valid.json().get("status").asString()).isEqualTo("DRAFT");
    }

    @Test
    void CAT_03_yayindan_sonra_duzenleme() {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var published = testData.standardEvent();
        var cancelled = testData.createEvent("Iptal", "Salon",
                clock.instant().plus(Duration.ofDays(20)),
                clock.instant().minus(Duration.ofDays(1)),
                clock.instant().plus(Duration.ofDays(19)),
                6, "CANCELLED", 2);

        Instant newStart = clock.instant().plus(Duration.ofDays(40));
        var body = eventBody(newStart, clock.instant().plus(Duration.ofDays(1)), newStart.minus(Duration.ofDays(1)), 4);

        assertThat(admin.put("/admin/events/" + published.id(), body).summary()).isEqualTo("409 EVENT_NOT_EDITABLE");
        assertThat(admin.put("/admin/events/" + cancelled.id(), body).summary()).isEqualTo("409 EVENT_NOT_EDITABLE");

        String pubName = jdbc.sql("SELECT name FROM event WHERE id = :id").param("id", published.id()).query(String.class).single();
        String canName = jdbc.sql("SELECT name FROM event WHERE id = :id").param("id", cancelled.id()).query(String.class).single();
        assertThat(pubName).isEqualTo(published.name());
        assertThat(canName).isEqualTo("Iptal");
    }

    @Test
    void CAT_05_draft_etkinlik_disaridan_gorunmez() {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var draft = testData.draftEvent(12);

        assertThat(api.anonymous().get("/events/" + draft.id()).summary()).isEqualTo("404 NOT_FOUND");
        var publicList = api.anonymous().get("/events");
        assertThat(publicList.status()).isEqualTo(200);
        assertThat(publicList.json().get("items").size()).isZero();

        var adminOne = admin.get("/admin/events/" + draft.id());
        assertThat(adminOne.status()).isEqualTo(200);
        assertThat(adminOne.json().get("status").asString()).isEqualTo("DRAFT");

        var adminList = admin.get("/admin/events");
        assertThat(adminList.status()).isEqualTo(200);
        assertThat(adminList.json().get("items").size()).isEqualTo(1);
        assertThat(adminList.json().get("items").get(0).get("status").asString()).isEqualTo("DRAFT");
    }

    @Test
    void CAT_07_baslamis_etkinlik_iptal_edilmez() {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        Instant t0 = clock.instant();
        Instant startsAt = t0.plus(Duration.ofDays(5));
        Instant open = t0.minus(Duration.ofDays(1));
        Instant close = startsAt.minus(Duration.ofHours(1));

        var e1 = testData.createEvent("E1", "Salon", startsAt, open, close, 6, "PUBLISHED", 2);
        var e2 = testData.createEvent("E2", "Salon", startsAt, open, close, 6, "PUBLISHED", 2);

        clock.set(startsAt.minusMillis(1));
        var c1 = admin.post("/admin/events/" + e1.id() + "/cancel", null);
        assertThat(c1.status()).isEqualTo(200);
        assertThat(c1.json().get("status").asString()).isEqualTo("CANCELLED");

        clock.set(startsAt);
        var c2 = admin.post("/admin/events/" + e2.id() + "/cancel", null);
        assertThat(c2.summary()).isEqualTo("409 EVENT_ALREADY_STARTED");

        String e2Status = jdbc.sql("SELECT status FROM event WHERE id = :id").param("id", e2.id()).query(String.class).single();
        assertThat(e2Status).isEqualTo("PUBLISHED");
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_event").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void GEN_10_draft_ve_olmayan_etkinlik_ayni_404_doner() {
        var draft = testData.draftEvent(2);
        var draftResp = api.anonymous().get("/events/" + draft.id());
        var missingResp = api.anonymous().get("/events/" + UUID.randomUUID());

        assertThat(draftResp.summary()).isEqualTo("404 NOT_FOUND");
        assertThat(missingResp.summary()).isEqualTo("404 NOT_FOUND");
        assertThat(draftResp.json().get("code").asString()).isEqualTo(missingResp.json().get("code").asString());
        assertThat(draftResp.json().get("status").asInt()).isEqualTo(missingResp.json().get("status").asInt());

        var user = api.asUser(testData.u1().id());
        assertThat(user.get("/admin/events/" + draft.id()).summary()).isEqualTo("403 FORBIDDEN");
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        assertThat(admin.get("/admin/events/" + UUID.randomUUID()).summary()).isEqualTo("404 NOT_FOUND");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "bozuk",
            "1:0:kimlik-degil",
            "9999999999999999:0:00000000-0000-0000-0000-000000000001",
            "31556889864403199:0:00000000-0000-0000-0000-000000000001",
            "-31557014167219200:0:00000000-0000-0000-0000-000000000001"
    })
    void GEN_08_gecersiz_sayfa_imleci_400_doner(String raw) {
        String cursor = Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        var resp = api.anonymous().get("/events?cursor=" + cursor);

        assertThat(resp.summary()).isEqualTo("400 VALIDATION_FAILED");
        assertThat(resp.json().get("errors").get(0).get("field").asString()).isEqualTo("cursor");
    }

    private static Map<String, Object> eventBody(Instant startsAt, Instant open, Instant close, Integer maxSeats) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", "Konser");
        map.put("venueName", "Ana Salon");
        map.put("startsAt", startsAt.toString());
        map.put("salesOpenAt", open.toString());
        map.put("salesCloseAt", close.toString());
        map.put("maxSeatsPerUser", maxSeats);
        return map;
    }
}
