package com.bilet.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
import com.bilet.support.IntegrationTest;
import com.bilet.support.MutableClock;
import com.bilet.support.RowLock;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;

@Tag("db")
class CommonDbIT extends IntegrationTest {

    @Autowired
    @Qualifier("clock")
    private Clock productionClock;

    @Autowired
    private RetryingTransaction retryingTransaction;

    @Test
    void GEN_04_mikrosaniye_yuvarlamasi_ve_veritabani_esitligi() {
        assertThat(productionClock).isNotInstanceOf(MutableClock.class);

        Instant last = null;
        for (int i = 0; i < 1_000; i++) {
            last = productionClock.instant();
            assertThat(last.getNano() % 1_000).isZero();
        }
        assertThat(last).isNotNull();

        UUID messageId = UUID.randomUUID();
        jdbc.sql("INSERT INTO processed_message (consumer, message_id, processed_at) "
                        + "VALUES (:consumer, :messageId, :processedAt)")
                .param("consumer", "gen-04")
                .param("messageId", messageId)
                .param("processedAt", OffsetDateTime.ofInstant(last, ZoneOffset.UTC))
                .update();

        Instant stored = jdbc.sql(
                        "SELECT processed_at FROM processed_message "
                                + "WHERE consumer = :consumer AND message_id = :messageId")
                .param("consumer", "gen-04")
                .param("messageId", messageId)
                .query(OffsetDateTime.class)
                .single()
                .toInstant();

        assertThat(stored).isEqualTo(last);
    }

    @Test
    void GEN_06a_deadlock_kurbani_yeniden_denenir() {
        Instant t0 = clock.instant();
        var eventA = testData.createEvent("A", "Salon", t0.plus(Duration.ofDays(30)),
                t0.minus(Duration.ofDays(1)), t0.plus(Duration.ofDays(29)), 6, "PUBLISHED", 0);
        var eventB = testData.createEvent("B", "Salon", t0.plus(Duration.ofDays(30)),
                t0.minus(Duration.ofDays(1)), t0.plus(Duration.ofDays(29)), 6, "PUBLISHED", 0);
        sqlCounter.reset();

        try (RowLock lock = rowLock()) {
            lock.lock("event", eventB.id());

            CompletableFuture<Void> job = CompletableFuture.runAsync(() -> retryingTransaction.run(ErrorCode.BUSY, () -> {
                jdbc.sql("UPDATE event SET name = name || '-ok' WHERE id = :id")
                        .param("id", eventA.id())
                        .update();
                jdbc.sql("UPDATE event SET name = name || '-ok' WHERE id = :id")
                        .param("id", eventB.id())
                        .update();
                return null;
            }));

            lock.awaitBlocked(1);
            lock.lock("event", eventA.id());
            lock.rollback();
            job.join();
        }

        assertThat(eventName(eventA.id())).isEqualTo("A-ok");
        assertThat(eventName(eventB.id())).isEqualTo("B-ok");
        assertThat(sqlCounter.sqlStateCount("40P01")).isEqualTo(1);
        assertThat(sqlCounter.transactions()).isEqualTo(2);
    }

    private String eventName(UUID eventId) {
        return jdbc.sql("SELECT name FROM event WHERE id = :id")
                .param("id", eventId)
                .query(String.class)
                .single();
    }
}
