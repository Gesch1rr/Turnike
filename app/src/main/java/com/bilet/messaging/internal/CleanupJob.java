package com.bilet.messaging.internal;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class CleanupJob {

    private static final String DELETE_OUTBOX_SQL =
            "DELETE FROM outbox_event "
                    + "WHERE id IN ("
                    + "    SELECT id FROM outbox_event "
                    + "    WHERE published_at IS NOT NULL AND published_at < :cutoff "
                    + "    LIMIT :limit"
                    + ")";

    private static final String DELETE_PROCESSED_SQL =
            "DELETE FROM processed_message "
                    + "WHERE (consumer, message_id) IN ("
                    + "    SELECT consumer, message_id FROM processed_message "
                    + "    WHERE processed_at < :cutoff "
                    + "    LIMIT :limit"
                    + ")";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final OutboxProperties properties;
    private final Clock clock;

    CleanupJob(JdbcClient jdbc, TransactionTemplate tx, OutboxProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(cron = "${app.jobs.cleanup.cron}")
    void scheduled() {
        runOnce(clock.instant());
    }

    void runOnce(Instant now) {
        int batchSize = properties.cleanupBatchSize();
        deleteInBatches(DELETE_OUTBOX_SQL, now.minus(properties.retention()), batchSize);
        deleteInBatches(DELETE_PROCESSED_SQL, now.minus(properties.processedMessageRetention()), batchSize);
    }

    private void deleteInBatches(String sql, Instant cutoff, int batchSize) {
        OffsetDateTime cutoffTs = OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC);
        int deleted;
        do {
            Integer count = tx.execute(status -> jdbc.sql(sql)
                    .param("cutoff", cutoffTs)
                    .param("limit", batchSize)
                    .update());
            deleted = count != null ? count : 0;
        } while (deleted >= batchSize);
    }
}
