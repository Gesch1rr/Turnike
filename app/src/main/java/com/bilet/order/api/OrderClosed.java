package com.bilet.order.api;

import com.bilet.messaging.api.DomainEvent;

import java.util.UUID;

public record OrderClosed(UUID orderId, CloseReason reason) implements DomainEvent {
    public String type() { return "order.closed"; }
    public UUID aggregateId() { return orderId; }
}
