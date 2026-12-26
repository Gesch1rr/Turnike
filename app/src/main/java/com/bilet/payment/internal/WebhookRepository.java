package com.bilet.payment.internal;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class WebhookRepository {

    private final JdbcClient jdbc;

    WebhookRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    boolean insertIfNew(String pspEventId, String type, String merchantReference, String rawPayload, Instant now) {
        return jdbc.sql(
                        "INSERT INTO psp_webhook (psp_event_id, type, merchant_reference, payload, outcome, received_at) "
                                + "VALUES (:eventId, :type, :ref, CAST(:payload AS jsonb), 'IGNORED', :now) "
                                + "ON CONFLICT (psp_event_id) DO NOTHING RETURNING psp_event_id")
                .param("eventId", pspEventId)
                .param("type", type)
                .param("ref", merchantReference)
                .param("payload", rawPayload)
                .param("now", ts(now))
                .query(String.class)
                .optional()
                .isPresent();
    }

    void updateOutcome(String pspEventId, WebhookOutcome outcome) {
        jdbc.sql("UPDATE psp_webhook SET outcome = :outcome WHERE psp_event_id = :eventId")
                .param("outcome", outcome.name())
                .param("eventId", pspEventId)
                .update();
    }

    void insertWithOutcomeIfAbsent(
            String pspEventId,
            String type,
            String merchantReference,
            String rawPayload,
            WebhookOutcome outcome,
            Instant now) {
        jdbc.sql(
                        "INSERT INTO psp_webhook (psp_event_id, type, merchant_reference, payload, outcome, received_at) "
                                + "VALUES (:eventId, :type, :ref, CAST(:payload AS jsonb), :outcome, :now) "
                                + "ON CONFLICT (psp_event_id) DO NOTHING")
                .param("eventId", pspEventId)
                .param("type", type)
                .param("ref", merchantReference)
                .param("payload", rawPayload)
                .param("outcome", outcome.name())
                .param("now", ts(now))
                .update();
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
