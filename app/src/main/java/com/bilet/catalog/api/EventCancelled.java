package com.bilet.catalog.api;

import com.bilet.messaging.api.DomainEvent;

import java.util.UUID;

public record EventCancelled(UUID eventId) implements DomainEvent {
    public String type() { return "event.cancelled"; }
    public UUID aggregateId() { return eventId; }
}
