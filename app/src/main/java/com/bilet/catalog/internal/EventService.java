package com.bilet.catalog.internal;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventCancelled;
import com.bilet.catalog.api.EventStatus;
import com.bilet.catalog.api.PublishGuard;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.messaging.api.Outbox;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class EventService {

    private final EventRepository events;
    private final JdbcClient jdbc;
    private final CatalogApi catalogApi;
    private final PublishGuard publishGuard;
    private final Outbox outbox;
    private final CatalogProperties properties;
    private final Clock clock;

    EventService(
            EventRepository events,
            JdbcClient jdbc,
            CatalogApi catalogApi,
            PublishGuard publishGuard,
            Outbox outbox,
            CatalogProperties properties,
            Clock clock
    ) {
        this.events = events;
        this.jdbc = jdbc;
        this.catalogApi = catalogApi;
        this.publishGuard = publishGuard;
        this.outbox = outbox;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    EventMutationResponse create(EventValidator.EventRequest request) {
        Instant now = clock.instant();
        EventValidator.ValidatedEvent valid = EventValidator.validate(request, now, properties);
        UUID eventId = UUID.randomUUID();
        EventEntity entity = new EventEntity(
                eventId,
                valid.name(),
                valid.venueName(),
                valid.startsAt(),
                valid.salesOpenAt(),
                valid.salesCloseAt(),
                valid.maxSeatsPerUser(),
                EventStatus.DRAFT,
                now
        );
        events.saveAndFlush(entity);
        return new EventMutationResponse(eventId, EventStatus.DRAFT);
    }

    @Transactional
    EventMutationResponse update(UUID eventId, EventValidator.EventRequest request) {
        EventValidator.ValidatedEvent valid = EventValidator.validate(request, clock.instant(), properties);
        catalogApi.lockDraft(eventId);
        EventEntity entity = events.findById(eventId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        entity.updateDetails(
                valid.name(),
                valid.venueName(),
                valid.startsAt(),
                valid.salesOpenAt(),
                valid.salesCloseAt(),
                valid.maxSeatsPerUser()
        );
        events.saveAndFlush(entity);
        return new EventMutationResponse(eventId, entity.status());
    }

    @Transactional
    EventMutationResponse publish(UUID eventId) {
        String status = jdbc.sql("SELECT status FROM event WHERE id = :id FOR NO KEY UPDATE")
                .param("id", eventId)
                .query(String.class)
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (!EventStatus.DRAFT.name().equals(status)) {
            throw new ApiException(ErrorCode.EVENT_NOT_EDITABLE);
        }
        publishGuard.check(eventId);
        int updated = jdbc.sql(
                        "UPDATE event SET status = 'PUBLISHED', published_at = :now "
                                + "WHERE id = :id AND status = 'DRAFT'")
                .param("id", eventId)
                .param("now", ts(clock.instant()))
                .update();
        if (updated != 1) {
            throw new ApiException(ErrorCode.EVENT_NOT_EDITABLE);
        }
        return new EventMutationResponse(eventId, EventStatus.PUBLISHED);
    }

    @Transactional
    EventMutationResponse cancel(UUID eventId) {
        Instant now = clock.instant();
        String previousStatus = jdbc.sql(
                        "WITH prev AS ("
                                + "SELECT id, status FROM event "
                                + "WHERE id = :id AND status IN ('DRAFT', 'PUBLISHED') AND starts_at > :now "
                                + "FOR NO KEY UPDATE"
                                + ") "
                                + "UPDATE event e SET status = 'CANCELLED', cancelled_at = :now "
                                + "FROM prev "
                                + "WHERE e.id = prev.id AND e.status IN ('DRAFT', 'PUBLISHED') AND e.starts_at > :now "
                                + "RETURNING prev.status")
                .param("id", eventId)
                .param("now", ts(now))
                .query(String.class)
                .optional()
                .orElse(null);
        if (previousStatus != null) {
            if (EventStatus.PUBLISHED.name().equals(previousStatus)) {
                outbox.append(new EventCancelled(eventId), now);
            }
            return new EventMutationResponse(eventId, EventStatus.CANCELLED);
        }
        StatusAndStart current = jdbc.sql("SELECT status, starts_at FROM event WHERE id = :id")
                .param("id", eventId)
                .query((rs, n) -> new StatusAndStart(
                        EventStatus.valueOf(rs.getString("status")),
                        rs.getObject("starts_at", OffsetDateTime.class).toInstant()))
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (current.status() == EventStatus.CANCELLED) {
            return new EventMutationResponse(eventId, EventStatus.CANCELLED);
        }
        if (!current.startsAt().isAfter(now)) {
            throw new ApiException(ErrorCode.EVENT_ALREADY_STARTED);
        }
        throw new ApiException(ErrorCode.EVENT_NOT_EDITABLE);
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private record StatusAndStart(EventStatus status, Instant startsAt) {}

    record EventMutationResponse(UUID eventId, EventStatus status) {}
}
