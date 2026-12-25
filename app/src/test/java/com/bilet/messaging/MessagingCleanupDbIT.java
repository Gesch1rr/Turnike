package com.bilet.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.notification.NotificationNeighborStubs;
import com.bilet.support.IntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

@Tag("db")
@Import(NotificationNeighborStubs.class)
class MessagingCleanupDbIT extends IntegrationTest {

    @Test
    void MSG_10_eski_kayitlarin_temizligi() {
        Instant t0 = clock.instant();
        OffsetDateTime oldPublished = ts(t0.minus(Duration.ofDays(7).plusMinutes(1)));
        OffsetDateTime recentPublished = ts(t0.minus(Duration.ofDays(6).plusHours(23)));
        OffsetDateTime oldUnpublished = ts(t0.minus(Duration.ofDays(30)));
        OffsetDateTime oldProcessed = ts(t0.minus(Duration.ofDays(14).plusMinutes(1)));
        OffsetDateTime recentProcessed = ts(t0.minus(Duration.ofDays(13)));

        jdbc.sql("INSERT INTO outbox_event (id, type, aggregate_id, payload, occurred_at, published_at, try_count, next_try_at) "
                        + "SELECT gen_random_uuid(), 'order.closed', gen_random_uuid(), '{}'::jsonb, :t, :t, 1, :t "
                        + "FROM generate_series(1, 2500)")
                .param("t", oldPublished).update();
        jdbc.sql("INSERT INTO outbox_event (id, type, aggregate_id, payload, occurred_at, published_at, try_count, next_try_at) "
                        + "SELECT gen_random_uuid(), 'order.closed', gen_random_uuid(), '{}'::jsonb, :t, :t, 1, :t "
                        + "FROM generate_series(1, 10)")
                .param("t", recentPublished).update();
        jdbc.sql("INSERT INTO outbox_event (id, type, aggregate_id, payload, occurred_at, published_at, try_count, next_try_at) "
                        + "SELECT gen_random_uuid(), 'order.closed', gen_random_uuid(), '{}'::jsonb, :t, NULL, 1, :t "
                        + "FROM generate_series(1, 5)")
                .param("t", oldUnpublished).update();
        jdbc.sql("INSERT INTO processed_message (consumer, message_id, processed_at) "
                        + "SELECT 'notification.order-paid', gen_random_uuid(), :t "
                        + "FROM generate_series(1, 1500)")
                .param("t", oldProcessed).update();
        jdbc.sql("INSERT INTO processed_message (consumer, message_id, processed_at) "
                        + "SELECT 'notification.order-paid', gen_random_uuid(), :t "
                        + "FROM generate_series(1, 10)")
                .param("t", recentProcessed).update();

        sqlCounter.reset();
        jobs.run("CleanupJob", t0);

        assertThat(jdbc.sql("SELECT count(*) FROM outbox_event").query(Integer.class).single()).isEqualTo(15);
        assertThat(jdbc.sql("SELECT count(*) FROM processed_message").query(Integer.class).single()).isEqualTo(10);
        assertThat(sqlCounter.countContaining("DELETE FROM outbox_event")).isGreaterThanOrEqualTo(3);
        assertThat(sqlCounter.countContaining("DELETE FROM processed_message")).isGreaterThanOrEqualTo(2);
    }

    @Test
    void GEN_12_outbox_50_kayittan_biri_hata_verir() {
        Instant t0 = clock.instant();
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            UUID id = UUID.randomUUID();
            ids.add(id);
            jdbc.sql("INSERT INTO outbox_event (id, type, aggregate_id, payload, occurred_at, published_at, try_count, next_try_at) "
                            + "VALUES (:id, 'order.closed', :agg, CAST(:payload AS jsonb), :now, NULL, 0, :now)")
                    .param("id", id).param("agg", UUID.randomUUID())
                    .param("payload", "{\"orderId\":\"" + UUID.randomUUID() + "\",\"reason\":\"DEADLINE\"}")
                    .param("now", ts(t0.plusMillis(i)))
                    .update();
        }
        UUID failingId = ids.get(16);
        faults.always("outbox_event", "BEFORE UPDATE",
                "NEW.published_at IS NOT NULL AND NEW.id = '" + failingId + "'::uuid");

        jobs.run("OutboxPublisher", t0.plusSeconds(1));

        assertThat(jdbc.sql("SELECT count(*) FROM outbox_event WHERE published_at IS NOT NULL")
                .query(Integer.class).single()).isEqualTo(49);
        assertThat(jdbc.sql("SELECT published_at FROM outbox_event WHERE id = :id")
                .param("id", failingId).query(OffsetDateTime.class).optional()).isEmpty();
        assertThat(jdbc.sql("SELECT try_count FROM outbox_event WHERE id = :id")
                .param("id", failingId).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT next_try_at FROM outbox_event WHERE id = :id")
                .param("id", failingId).query(OffsetDateTime.class).single().toInstant())
                .isEqualTo(t0.plusSeconds(31));
        assertThat(metrics.delta("job.failed", "job", "OutboxPublisher")).isEqualTo(1.0);

        faults.clear();
        jobs.run("OutboxPublisher", t0.plusSeconds(31));

        assertThat(jdbc.sql("SELECT count(*) FROM outbox_event WHERE published_at IS NOT NULL")
                .query(Integer.class).single()).isEqualTo(50);
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
