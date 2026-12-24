package com.bilet.order.api;

import com.bilet.messaging.api.DomainEvent;

import java.util.UUID;

public record OrderPaid(UUID orderId) implements DomainEvent {
    public String type() { return "order.paid"; }
    public UUID aggregateId() { return orderId; }
}
