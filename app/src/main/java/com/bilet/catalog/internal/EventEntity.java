package com.bilet.catalog.internal;

import com.bilet.catalog.api.EventStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "event")
class EventEntity {

    @Id
    private UUID id;

    @Column(nullable = false)
    private String name;

    @Column(name = "venue_name", nullable = false)
    private String venueName;

    @Column(name = "starts_at", nullable = false)
    private Instant startsAt;

    @Column(name = "sales_open_at", nullable = false)
    private Instant salesOpenAt;

    @Column(name = "sales_close_at", nullable = false)
    private Instant salesCloseAt;

    @Column(name = "max_seats_per_user", nullable = false)
    private int maxSeatsPerUser;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private EventStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    protected EventEntity() {}

    EventEntity(
            UUID id,
            String name,
            String venueName,
            Instant startsAt,
            Instant salesOpenAt,
            Instant salesCloseAt,
            int maxSeatsPerUser,
            EventStatus status,
            Instant createdAt
    ) {
        this.id = id;
        this.name = name;
        this.venueName = venueName;
        this.startsAt = startsAt;
        this.salesOpenAt = salesOpenAt;
        this.salesCloseAt = salesCloseAt;
        this.maxSeatsPerUser = maxSeatsPerUser;
        this.status = status;
        this.createdAt = createdAt;
    }

    void updateDetails(
            String name,
            String venueName,
            Instant startsAt,
            Instant salesOpenAt,
            Instant salesCloseAt,
            int maxSeatsPerUser
    ) {
        this.name = name;
        this.venueName = venueName;
        this.startsAt = startsAt;
        this.salesOpenAt = salesOpenAt;
        this.salesCloseAt = salesCloseAt;
        this.maxSeatsPerUser = maxSeatsPerUser;
    }

    UUID id() {
        return id;
    }

    EventStatus status() {
        return status;
    }
}
