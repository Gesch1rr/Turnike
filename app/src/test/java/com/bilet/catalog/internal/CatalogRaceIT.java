package com.bilet.catalog.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.support.IntegrationTest;
import com.bilet.support.RaceRunner;
import com.bilet.support.RowLock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("yaris")
class CatalogRaceIT extends IntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(CatalogRaceIT.class);

    @Autowired
    private CatalogApi catalogApi;

    @Autowired
    private TransactionTemplate tx;

    @Test
    void CAT_04a_iki_admin_ayni_anda_iptal_eder() throws Exception {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        int rounds = 40 * Integer.getInteger("yaris.kat", 1);

        for (int r = 0; r < rounds; r++) {
            var event = testData.standardEvent();
            Map<String, Integer> counts = RaceRunner.race(2, i ->
                    admin.post("/admin/events/" + event.id() + "/cancel", null).summary());
            assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of("200", 2));
            int outboxCount = jdbc.sql(
                            "SELECT count(*) FROM outbox_event WHERE aggregate_id = :id AND type = 'event.cancelled'")
                    .param("id", event.id())
                    .query(Integer.class)
                    .single();
            assertThat(outboxCount).isEqualTo(1);
        }
    }

    @Test
    void CAT_10a_yayin_once_biter_lock_draft_gec_kalir() {
        var draft = testData.draftEvent(12);
        try (RowLock lock = rowLock()) {
            lock.execute("UPDATE event SET status = 'PUBLISHED', published_at = ? WHERE id = ?",
                    OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC), draft.id());
            var future = CompletableFuture.supplyAsync(() -> {
                try {
                    tx.executeWithoutResult(s -> catalogApi.lockDraft(draft.id()));
                    return "LOCKED";
                } catch (ApiException ex) {
                    return ex.code().name();
                }
            });
            lock.awaitBlocked(1);
            lock.commit();
            assertThat(future.join()).isEqualTo(ErrorCode.EVENT_NOT_EDITABLE.name());
        }
        int seats = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id")
                .param("id", draft.id()).query(Integer.class).single();
        assertThat(seats).isEqualTo(12);
    }

    @Test
    void CAT_10b_yukleme_once_baslar_yayin_bekler() {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var draft = testData.draftEvent(12);
        try (RowLock lock = rowLock()) {
            lock.lock("event", draft.id());
            for (int n = 13; n <= 17; n++) {
                lock.execute("INSERT INTO event_seat (event_id, section, row_label, seat_number, price_minor, status) "
                        + "VALUES (?, 'A', '1', ?, 10000, 'AVAILABLE')", draft.id(), n);
            }
            var publishFuture = CompletableFuture.supplyAsync(() ->
                    admin.post("/admin/events/" + draft.id() + "/publish", null));
            lock.awaitBlocked(1);
            lock.commit();
            assertThat(publishFuture.join().status()).isEqualTo(200);
        }
        int seats = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id")
                .param("id", draft.id()).query(Integer.class).single();
        assertThat(seats).isEqualTo(17);
    }

    @Test
    void CAT_10c_yukleme_ile_yayin_rastgele_sirada() throws Exception {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        long seed = System.nanoTime();
        log.info("CAT-10c seed={}", seed);
        Random random = new Random(seed);
        int rounds = 40 * Integer.getInteger("yaris.kat", 1);
        int uploadWon = 0;
        int publishWon = 0;

        for (int r = 0; r < rounds; r++) {
            var draft = testData.draftEvent(12);
            long uploadDelayNanos = random.nextLong(0, 12_000_000L);
            long publishDelayNanos = random.nextLong(0, 4_000_000L);
            String[] outcomes = new String[2];
            Map<String, Integer> counts = RaceRunner.race(2, i -> {
                if (i == 0) {
                    LockSupport.parkNanos(uploadDelayNanos);
                    try {
                        tx.executeWithoutResult(s -> {
                            catalogApi.lockDraft(draft.id());
                            jdbc.sql("INSERT INTO event_seat (event_id, section, row_label, seat_number, price_minor, status) "
                                            + "VALUES (:id, 'B', '1', 1, 10000, 'AVAILABLE')")
                                    .param("id", draft.id()).update();
                        });
                        outcomes[0] = "201";
                    } catch (ApiException ex) {
                        outcomes[0] = "409 " + ex.code().name();
                    }
                    return outcomes[0];
                } else {
                    LockSupport.parkNanos(publishDelayNanos);
                    outcomes[1] = admin.post("/admin/events/" + draft.id() + "/publish", null).summary();
                    return outcomes[1];
                }
            });
            assertThat(counts.keySet()).as("seed=%d", seed).noneMatch(k -> k.startsWith("!!"));
            assertThat(outcomes[1]).as("seed=%d", seed).isEqualTo("200");
            int seats = jdbc.sql("SELECT count(*) FROM event_seat WHERE event_id = :id")
                    .param("id", draft.id()).query(Integer.class).single();
            if ("201".equals(outcomes[0])) {
                assertThat(seats).isEqualTo(13);
                uploadWon++;
            } else {
                assertThat(outcomes[0]).isEqualTo("409 EVENT_NOT_EDITABLE");
                assertThat(seats).isEqualTo(12);
                publishWon++;
            }
        }
        assertThat(uploadWon).as("uploadWon seed=%d", seed).isPositive();
        assertThat(publishWon).as("publishWon seed=%d", seed).isPositive();
    }

    @Test
    void CAT_11a_yayinlanan_etkinlige_gec_kalan_duzenleme() {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var draft = testData.draftEvent(12);
        Instant newStart = draft.startsAt().plus(Duration.ofDays(5));
        Map<String, Object> body = Map.of(
                "name", "Degismis Ad",
                "venueName", "Yeni Salon",
                "startsAt", newStart.toString(),
                "salesOpenAt", draft.salesOpenAt().toString(),
                "salesCloseAt", draft.salesCloseAt().toString(),
                "maxSeatsPerUser", 4
        );
        try (RowLock lock = rowLock()) {
            lock.execute("UPDATE event SET status = 'PUBLISHED', published_at = ? WHERE id = ?",
                    OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC), draft.id());
            var editFuture = CompletableFuture.supplyAsync(() -> admin.put("/admin/events/" + draft.id(), body));
            lock.awaitBlocked(1);
            lock.commit();
            assertThat(editFuture.join().summary()).isEqualTo("409 EVENT_NOT_EDITABLE");
        }
        var row = jdbc.sql("SELECT status, name, starts_at FROM event WHERE id = :id")
                .param("id", draft.id())
                .query((rs, n) -> new Object[] {
                        rs.getString("status"),
                        rs.getString("name"),
                        rs.getObject("starts_at", OffsetDateTime.class).toInstant()
                })
                .single();
        assertThat(row[0]).isEqualTo("PUBLISHED");
        assertThat(row[1]).isEqualTo(draft.name());
        assertThat(row[2]).isEqualTo(draft.startsAt());
    }

    @Test
    void CAT_11b_duzenleme_ile_yayin_rastgele_sirada() throws Exception {
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        long seed = System.nanoTime();
        log.info("CAT-11b seed={}", seed);
        Random random = new Random(seed);
        int rounds = 40 * Integer.getInteger("yaris.kat", 1);
        int editWon = 0;
        int publishWon = 0;

        for (int r = 0; r < rounds; r++) {
            var draft = testData.draftEvent(12);
            long editDelayNanos = random.nextLong(0, 8_000_000L);
            long publishDelayNanos = random.nextLong(0, 8_000_000L);
            Map<String, Object> body = Map.of(
                    "name", "Yeni Ad",
                    "venueName", "Ana Salon",
                    "startsAt", draft.startsAt().toString(),
                    "salesOpenAt", draft.salesOpenAt().toString(),
                    "salesCloseAt", draft.salesCloseAt().toString(),
                    "maxSeatsPerUser", 6
            );
            String[] outcomes = new String[2];
            Map<String, Integer> counts = RaceRunner.race(2, i -> {
                if (i == 0) {
                    LockSupport.parkNanos(editDelayNanos);
                    outcomes[0] = admin.put("/admin/events/" + draft.id(), body).summary();
                    return outcomes[0];
                } else {
                    LockSupport.parkNanos(publishDelayNanos);
                    outcomes[1] = admin.post("/admin/events/" + draft.id() + "/publish", null).summary();
                    return outcomes[1];
                }
            });
            assertThat(counts.keySet()).as("seed=%d", seed).noneMatch(k -> k.startsWith("!!"));
            assertThat(outcomes[1]).as("seed=%d", seed).isEqualTo("200");
            var row = jdbc.sql("SELECT status, name FROM event WHERE id = :id")
                    .param("id", draft.id())
                    .query((rs, n) -> new String[] {rs.getString("status"), rs.getString("name")})
                    .single();
            assertThat(row[0]).isEqualTo("PUBLISHED");
            if ("200".equals(outcomes[0])) {
                assertThat(row[1]).isEqualTo("Yeni Ad");
                editWon++;
            } else {
                assertThat(outcomes[0]).isEqualTo("409 EVENT_NOT_EDITABLE");
                assertThat(row[1]).isEqualTo(draft.name());
                publishWon++;
            }
        }
        assertThat(editWon).as("editWon seed=%d", seed).isPositive();
        assertThat(publishWon).as("publishWon seed=%d", seed).isPositive();
    }
}
