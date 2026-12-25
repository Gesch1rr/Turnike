package com.bilet.messaging.internal;

import com.bilet.messaging.api.DomainEvent;
import com.bilet.messaging.api.Outbox;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
class JdbcOutbox implements Outbox {

    private static final String INSERT_SQL =
            "INSERT INTO outbox_event (id, type, aggregate_id, payload, occurred_at, next_try_at) "
                    + "VALUES (:id, :type, :aggregateId, CAST(:payload AS jsonb), :now, :now)";

    private final JdbcClient jdbc;
    private final JsonMapper jsonMapper;

    JdbcOutbox(JdbcClient jdbc, JsonMapper jsonMapper) {
        this.jdbc = jdbc;
        this.jsonMapper = jsonMapper;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(DomainEvent event, Instant now) {
        OffsetDateTime ts = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        jdbc.sql(INSERT_SQL)
                .param("id", UUID.randomUUID())
                .param("type", event.type())
                .param("aggregateId", event.aggregateId())
                .param("payload", jsonMapper.writeValueAsString(event))
                .param("now", ts)
                .update();
    }
}
