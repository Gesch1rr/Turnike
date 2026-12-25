package com.bilet.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.IntegrationTest;
import com.bilet.support.RaceRunner;
import com.bilet.support.RowLock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("yaris")
class CommonRaceIT extends IntegrationTest {

    @Autowired
    private TransactionTemplate tx;

    @Test
    void GEN_03a_saati_kayik_iki_sunucu_ayni_satiri_degistirir() throws Exception {
        int rounds = 150 * Math.max(1, Integer.getInteger("yaris.kat", 1));
        var event = testData.standardEvent();
        var users = testData.users(rounds);
        Instant boundary = clock.instant();
        OffsetDateTime boundaryTs = OffsetDateTime.ofInstant(boundary, ZoneOffset.UTC);

        int checkedOutWins = 0;
        int expiredWins = 0;

        for (int round = 0; round < rounds; round++) {
            UUID holdId = UUID.randomUUID();
            UUID userId = users.get(round).id();
            jdbc.sql("INSERT INTO seat_hold (id, event_id, user_id, seat_count, status, expires_at, created_at, updated_at) "
                            + "VALUES (:id, :eventId, :userId, 1, 'ACTIVE', :exp, :now, :now)")
                    .param("id", holdId)
                    .param("eventId", event.id())
                    .param("userId", userId)
                    .param("exp", boundaryTs)
                    .param("now", boundaryTs.minusMinutes(10))
                    .update();

            Map<String, Integer> res = RaceRunner.race(2, no -> {
                Duration drift = no == 0 ? Duration.ofSeconds(-2) : Duration.ofSeconds(2);
                return clock.withDrift(drift, () -> {
                    OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
                    Integer rows = tx.execute(status -> {
                        if (no == 0) {
                            return jdbc.sql("UPDATE seat_hold SET status = 'CHECKED_OUT', updated_at = :now "
                                            + "WHERE id = :id AND status = 'ACTIVE' AND expires_at > :now")
                                    .param("now", now)
                                    .param("id", holdId)
                                    .update();
                        }
                        return jdbc.sql("UPDATE seat_hold SET status = 'EXPIRED', updated_at = :now "
                                        + "WHERE id = :id AND status = 'ACTIVE' AND expires_at <= :now")
                                .param("now", now)
                                .param("id", holdId)
                                .update();
                    });
                    return (no == 0 ? "CHECKED_OUT:" : "EXPIRED:") + rows;
                });
            });

            assertThat(res.keySet()).noneMatch(k -> k.startsWith("!!"));
            int co1 = res.getOrDefault("CHECKED_OUT:1", 0);
            int co0 = res.getOrDefault("CHECKED_OUT:0", 0);
            int ex1 = res.getOrDefault("EXPIRED:1", 0);
            int ex0 = res.getOrDefault("EXPIRED:0", 0);
            assertThat(co1 + ex1).as("round %d affected=1 count", round).isEqualTo(1);
            assertThat(co0 + ex0).as("round %d affected=0 count", round).isEqualTo(1);

            String finalStatus = jdbc.sql("SELECT status FROM seat_hold WHERE id = :id")
                    .param("id", holdId)
                    .query(String.class)
                    .single();
            if (co1 == 1) {
                checkedOutWins++;
                assertThat(finalStatus).isEqualTo("CHECKED_OUT");
            } else {
                expiredWins++;
                assertThat(finalStatus).isEqualTo("EXPIRED");
            }
        }

        assertThat(checkedOutWins).isPositive();
        assertThat(expiredWins).isPositive();
        assertThat(checkedOutWins + expiredWins).isEqualTo(rounds);
    }

    @Test
    void GEN_07_ust_satir_kilitliyken_alt_satir_eklenir() throws Exception {
        int rounds = 40 * Math.max(1, Integer.getInteger("yaris.kat", 1));
        var order = testData.pendingOrder();
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        sqlCounter.reset();

        for (int round = 0; round < rounds; round++) {
            int currentRound = round;
            try (RowLock lock = rowLock()) {
                lock.lock("orders", order.id());

                Map<String, Integer> res = RaceRunner.race(20, i -> {
                    UUID attemptId = UUID.randomUUID();
                    String clientKey = "gen07-" + currentRound + "-" + i + "-key";
                    tx.executeWithoutResult(status -> jdbc.sql(
                                    "INSERT INTO payment_attempt "
                                            + "(id, order_id, client_key, request_hash, status, amount_minor, "
                                            + "check_count, next_check_at, needs_review, created_at, updated_at) "
                                            + "VALUES (:id, :orderId, :key, :hash, 'DECLINED', :amount, "
                                            + "0, :now, false, :now, :now)")
                            .param("id", attemptId)
                            .param("orderId", order.id())
                            .param("key", clientKey)
                            .param("hash", "hash-" + i)
                            .param("amount", order.totalMinor())
                            .param("now", now)
                            .update());
                    return "OK";
                });

                assertThat(res).as("round %d", currentRound).containsEntry("OK", 20).hasSize(1);
                assertThat(lock.blockedSessions()).isZero();
            }
        }

        assertThat(sqlCounter.sqlStateCount("55P03")).isZero();
        Integer inserted = jdbc.sql("SELECT count(*) FROM payment_attempt WHERE order_id = :id")
                .param("id", order.id())
                .query(Integer.class)
                .single();
        assertThat(inserted).isEqualTo(20 * rounds);
    }
}
