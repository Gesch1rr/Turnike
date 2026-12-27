package com.bilet.catalog.internal;

import com.bilet.catalog.api.EventStatus;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class EventQueryService {

    private final JdbcClient jdbc;
    private final Clock clock;

    EventQueryService(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    EventDetailResponse getPublic(UUID eventId) {
        EventDetailResponse event = findDetail(eventId);
        if (event.status() == EventStatus.DRAFT) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        return event;
    }

    EventDetailResponse getAdmin(UUID eventId) {
        return findDetail(eventId);
    }

    PublicEventPageResponse listPublic(String rawCursor, Integer rawLimit) {
        int limit = EventValidator.validateLimit(rawLimit);
        EventCursor cursor = EventCursor.decode(rawCursor);
        Instant now = clock.instant();
        List<EventRow> rows;
        if (cursor == null) {
            rows = jdbc.sql(
                            "SELECT id, name, venue_name, starts_at, sales_open_at, sales_close_at, status "
                                    + "FROM event WHERE status = 'PUBLISHED' AND starts_at > :now "
                                    + "ORDER BY starts_at ASC, id ASC LIMIT :lim")
                    .param("now", ts(now))
                    .param("lim", limit + 1)
                    .query(EventQueryService::mapRow)
                    .list();
        } else {
            rows = jdbc.sql(
                            "SELECT id, name, venue_name, starts_at, sales_open_at, sales_close_at, status "
                                    + "FROM event WHERE status = 'PUBLISHED' AND starts_at > :now "
                                    + "AND (starts_at, id) > (:cStarts, :cId) "
                                    + "ORDER BY starts_at ASC, id ASC LIMIT :lim")
                    .param("now", ts(now))
                    .param("cStarts", ts(cursor.startsAt()))
                    .param("cId", cursor.id())
                    .param("lim", limit + 1)
                    .query(EventQueryService::mapRow)
                    .list();
        }
        String nextCursor = rows.size() > limit
                ? EventCursor.encode(rows.get(limit - 1).startsAt(), rows.get(limit - 1).id())
                : null;
        List<PublicEventSummary> items = rows.stream()
                .limit(limit)
                .map(r -> new PublicEventSummary(
                        r.id(), r.name(), r.venueName(), r.startsAt(), r.salesOpenAt(), r.salesCloseAt()))
                .toList();
        return new PublicEventPageResponse(items, nextCursor);
    }

    AdminEventPageResponse listAdmin(String rawCursor, Integer rawLimit) {
        int limit = EventValidator.validateLimit(rawLimit);
        EventCursor cursor = EventCursor.decode(rawCursor);
        List<EventRow> rows;
        if (cursor == null) {
            rows = jdbc.sql(
                            "SELECT id, name, venue_name, starts_at, sales_open_at, sales_close_at, status "
                                    + "FROM event ORDER BY starts_at ASC, id ASC LIMIT :lim")
                    .param("lim", limit + 1)
                    .query(EventQueryService::mapRow)
                    .list();
        } else {
            rows = jdbc.sql(
                            "SELECT id, name, venue_name, starts_at, sales_open_at, sales_close_at, status "
                                    + "FROM event WHERE (starts_at, id) > (:cStarts, :cId) "
                                    + "ORDER BY starts_at ASC, id ASC LIMIT :lim")
                    .param("cStarts", ts(cursor.startsAt()))
                    .param("cId", cursor.id())
                    .param("lim", limit + 1)
                    .query(EventQueryService::mapRow)
                    .list();
        }
        String nextCursor = rows.size() > limit
                ? EventCursor.encode(rows.get(limit - 1).startsAt(), rows.get(limit - 1).id())
                : null;
        List<AdminEventSummary> items = rows.stream()
                .limit(limit)
                .map(r -> new AdminEventSummary(
                        r.id(), r.name(), r.venueName(), r.startsAt(), r.salesOpenAt(), r.salesCloseAt(), r.status()))
                .toList();
        return new AdminEventPageResponse(items, nextCursor);
    }

    private EventDetailResponse findDetail(UUID eventId) {
        return jdbc.sql(
                        "SELECT id, name, venue_name, starts_at, sales_open_at, sales_close_at, "
                                + "max_seats_per_user, status FROM event WHERE id = :id")
                .param("id", eventId)
                .query((rs, n) -> new EventDetailResponse(
                        rs.getObject("id", UUID.class),
                        rs.getString("name"),
                        rs.getString("venue_name"),
                        rs.getObject("starts_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("sales_open_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("sales_close_at", OffsetDateTime.class).toInstant(),
                        rs.getInt("max_seats_per_user"),
                        EventStatus.valueOf(rs.getString("status"))))
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }

    private static EventRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new EventRow(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getString("venue_name"),
                rs.getObject("starts_at", OffsetDateTime.class).toInstant(),
                rs.getObject("sales_open_at", OffsetDateTime.class).toInstant(),
                rs.getObject("sales_close_at", OffsetDateTime.class).toInstant(),
                EventStatus.valueOf(rs.getString("status")));
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private record EventRow(
            UUID id, String name, String venueName, Instant startsAt,
            Instant salesOpenAt, Instant salesCloseAt, EventStatus status
    ) {}

    record EventDetailResponse(
            UUID id, String name, String venueName, Instant startsAt,
            Instant salesOpenAt, Instant salesCloseAt, int maxSeatsPerUser, EventStatus status
    ) {}

    record PublicEventSummary(
            UUID id, String name, String venueName, Instant startsAt,
            Instant salesOpenAt, Instant salesCloseAt
    ) {}

    record PublicEventPageResponse(List<PublicEventSummary> items, @Nullable String nextCursor) {}

    record AdminEventSummary(
            UUID id, String name, String venueName, Instant startsAt,
            Instant salesOpenAt, Instant salesCloseAt, EventStatus status
    ) {}

    record AdminEventPageResponse(List<AdminEventSummary> items, @Nullable String nextCursor) {}
}
