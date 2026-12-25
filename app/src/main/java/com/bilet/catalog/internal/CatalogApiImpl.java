package com.bilet.catalog.internal;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventStatus;
import com.bilet.catalog.api.EventView;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class CatalogApiImpl implements CatalogApi {

    private final JdbcClient jdbc;

    CatalogApiImpl(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public EventView get(UUID eventId) {
        return jdbc.sql(
                        "SELECT id, name, venue_name, starts_at, max_seats_per_user, status "
                                + "FROM event WHERE id = :id")
                .param("id", eventId)
                .query((rs, rowNum) -> new EventView(
                        rs.getObject("id", UUID.class),
                        rs.getString("name"),
                        rs.getString("venue_name"),
                        rs.getObject("starts_at", OffsetDateTime.class).toInstant(),
                        rs.getInt("max_seats_per_user"),
                        EventStatus.valueOf(rs.getString("status"))))
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }

    @Override
    public EventView requireOnSale(UUID eventId, Instant now) {
        SaleRow row = jdbc.sql(
                        "SELECT id, name, venue_name, starts_at, sales_open_at, sales_close_at, "
                                + "max_seats_per_user, status "
                                + "FROM event WHERE id = :id")
                .param("id", eventId)
                .query((rs, rowNum) -> new SaleRow(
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
        if (row.status() == EventStatus.DRAFT) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        if (!isOnSale(row.status(), row.salesOpenAt(), row.salesCloseAt(), now)) {
            throw new ApiException(ErrorCode.EVENT_NOT_ON_SALE);
        }
        return new EventView(
                row.id(), row.name(), row.venueName(), row.startsAt(), row.maxSeatsPerUser(), row.status());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockDraft(UUID eventId) {
        String status = jdbc.sql("SELECT status FROM event WHERE id = :id FOR NO KEY UPDATE")
                .param("id", eventId)
                .query(String.class)
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (!EventStatus.DRAFT.name().equals(status)) {
            throw new ApiException(ErrorCode.EVENT_NOT_EDITABLE);
        }
    }

    static boolean isOnSale(EventStatus status, Instant salesOpenAt, Instant salesCloseAt, Instant now) {
        return status == EventStatus.PUBLISHED && !now.isBefore(salesOpenAt) && now.isBefore(salesCloseAt);
    }

    private record SaleRow(
            UUID id,
            String name,
            String venueName,
            Instant startsAt,
            Instant salesOpenAt,
            Instant salesCloseAt,
            int maxSeatsPerUser,
            EventStatus status
    ) {}
}
