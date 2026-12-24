package com.bilet.catalog.api;

import java.time.Instant;
import java.util.UUID;

public interface CatalogApi {
    EventView get(UUID eventId);
    EventView requireOnSale(UUID eventId, Instant now);
    void lockDraft(UUID eventId);
}
