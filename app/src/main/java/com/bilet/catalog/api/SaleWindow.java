package com.bilet.catalog.api;

import java.time.Instant;

public record SaleWindow(EventStatus status, Instant salesOpenAt, Instant salesCloseAt) {

    public boolean isOpenAt(Instant now) {
        return status == EventStatus.PUBLISHED && !now.isBefore(salesOpenAt) && now.isBefore(salesCloseAt);
    }
}
