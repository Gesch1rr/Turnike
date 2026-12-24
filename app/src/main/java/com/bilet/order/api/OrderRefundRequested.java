package com.bilet.order.api;

import com.bilet.messaging.api.DomainEvent;

import java.util.UUID;

public record OrderRefundRequested(UUID orderId, UUID attemptId, long amountMinor, RefundReason reason)
        implements DomainEvent {
    public String type() { return "order.refund-requested"; }
    public UUID aggregateId() { return orderId; }
}
