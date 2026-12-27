package com.bilet.catalog.internal;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventStatus;
import com.bilet.catalog.api.EventView;
import com.bilet.catalog.api.SaleWindow;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Clock;
import java.time.Duration;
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
    private final Cache<UUID, SaleWindow> saleWindows;

    CatalogApiImpl(JdbcClient jdbc, Clock clock, CatalogProperties properties) {
        this.jdbc = jdbc;
        this.saleWindows = Caffeine.newBuilder()
                .expireAfterWrite(properties.saleWindowCacheTtl())
                .maximumSize(10_000L)
                .ticker(() -> Duration.between(Instant.EPOCH, clock.instant()).toNanos())
                .build();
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
        if (!new SaleWindow(row.status(), row.salesOpenAt(), row.salesCloseAt()).isOpenAt(now)) {
            throw new ApiException(ErrorCode.EVENT_NOT_ON_SALE);
        }
        return new EventView(
                row.id(), row.name(), row.venueName(), row.startsAt(), row.maxSeatsPerUser(), row.status());
    }

    @Override
    public SaleWindow saleWindow(UUID eventId) {
        return saleWindows.get(eventId, this::loadSaleWindow);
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

    private SaleWindow loadSaleWindow(UUID eventId) {
        return jdbc.sql("SELECT status, sales_open_at, sales_close_at FROM event WHERE id = :id")
                .param("id", eventId)
                .query((rs, rowNum) -> new SaleWindow(
                        EventStatus.valueOf(rs.getString("status")),
                        rs.getObject("sales_open_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("sales_close_at", OffsetDateTime.class).toInstant()))
                .optional()
                .filter(window -> window.status() != EventStatus.DRAFT)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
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
