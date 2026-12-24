package com.bilet.messaging.api;

import java.util.UUID;

public interface DomainEvent {
    String type();
    UUID aggregateId();
}
