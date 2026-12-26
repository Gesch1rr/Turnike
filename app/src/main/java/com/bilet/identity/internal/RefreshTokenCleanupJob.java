package com.bilet.identity.internal;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class RefreshTokenCleanupJob {

    private static final String DELETE_SQL =
            "DELETE FROM refresh_token "
                    + "WHERE id IN ("
                    + "    SELECT id FROM refresh_token "
                    + "    WHERE expires_at < :now "
                    + "    LIMIT :limit"
                    + ")";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final IdentityProperties properties;
    private final Clock clock;

    RefreshTokenCleanupJob(JdbcClient jdbc, TransactionTemplate tx, IdentityProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(cron = "${app.jobs.refresh-token-cleanup.cron}")
    void scheduled() {
        runOnce(clock.instant());
    }

    void runOnce(Instant now) {
        int batchSize = properties.refresh().cleanupBatchSize();
        OffsetDateTime nowTs = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        int deleted;
        do {
            Integer count = tx.execute(status -> jdbc.sql(DELETE_SQL)
                    .param("now", nowTs)
                    .param("limit", batchSize)
                    .update());
            deleted = count != null ? count : 0;
        } while (deleted >= batchSize);
    }
}
