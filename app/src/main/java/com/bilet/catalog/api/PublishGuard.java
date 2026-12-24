package com.bilet.catalog.api;

import java.util.UUID;

public interface PublishGuard {
    void check(UUID eventId);
}
