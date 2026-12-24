package com.bilet.payment.api;

import com.bilet.messaging.api.DomainEvent;
import com.bilet.order.api.RefundReason;

import java.util.UUID;

public record PaymentRefunded(UUID orderId, UUID refundId, long amountMinor, RefundReason reason)
        implements DomainEvent {
    public String type() { return "payment.refunded"; }
    public UUID aggregateId() { return orderId; }
}
