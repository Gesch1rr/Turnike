package com.bilet.messaging.internal;

import com.bilet.messaging.api.ProcessedMessages;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class JdbcProcessedMessages implements ProcessedMessages {

    private static final String INSERT_SQL =
            "INSERT INTO processed_message (consumer, message_id, processed_at) "
                    + "VALUES (:consumer, :messageId, :now) "
                    + "ON CONFLICT (consumer, message_id) DO NOTHING";

    private final JdbcClient jdbc;
    private final Clock clock;

    JdbcProcessedMessages(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean markIfNew(String consumer, UUID messageId) {
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        int updated = jdbc.sql(INSERT_SQL)
                .param("consumer", consumer)
                .param("messageId", messageId)
                .param("now", now)
                .update();
        return updated == 1;
    }
}
