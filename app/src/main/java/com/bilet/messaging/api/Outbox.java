package com.bilet.messaging.api;

import java.time.Instant;

public interface Outbox {
    void append(DomainEvent event, Instant now);
}
