package com.bilet.order.internal;

import com.bilet.inventory.api.HoldStatus;
import com.bilet.inventory.api.InventoryApi;
import com.bilet.messaging.api.Outbox;
import com.bilet.order.api.CloseReason;
import com.bilet.order.api.OrderClosed;
import com.bilet.order.api.OrderRefundRequested;
import com.bilet.order.api.OrderStatus;
import com.bilet.order.api.RefundReason;
import com.bilet.order.internal.OrderRepository.OrderRow;
import com.bilet.ticketing.api.TicketingApi;
import java.time.Instant;
import org.springframework.stereotype.Component;

@Component
class OrderTransitionHelper {

    private final OrderRepository orderRepository;
    private final InventoryApi inventoryApi;
    private final TicketingApi ticketingApi;
    private final Outbox outbox;

    OrderTransitionHelper(
            OrderRepository orderRepository,
            InventoryApi inventoryApi,
            TicketingApi ticketingApi,
            Outbox outbox
    ) {
        this.orderRepository = orderRepository;
        this.inventoryApi = inventoryApi;
        this.ticketingApi = ticketingApi;
        this.outbox = outbox;
    }

    void closePendingOrder(OrderRow order, OrderStatus targetStatus, CloseReason reason, Instant now) {
        int updated = orderRepository.markClosed(order.id(), targetStatus, reason, now);
        if (updated != 1) {
            throw new IllegalStateException("Order state transition failed for " + order.id());
        }
        HoldStatus holdEnd = reason == CloseReason.DEADLINE ? HoldStatus.EXPIRED : HoldStatus.RELEASED;
        inventoryApi.releaseHeld(order.holdId(), holdEnd, now);
        outbox.append(new OrderClosed(order.id(), reason), now);
    }

    void startPaidRefund(
            OrderRow order,
            CloseReason closeReason,
            RefundReason refundReason,
            boolean forEvent,
            Instant now
    ) {
        inventoryApi.releaseSold(order.holdId(), now);
        if (forEvent) {
            ticketingApi.voidForEvent(order.id(), now);
        } else {
            ticketingApi.voidForUser(order.id(), now);
        }
        int updated = orderRepository.markRefundPending(order.id(), closeReason, now);
        if (updated != 1) {
            throw new IllegalStateException("Order refund transition failed for " + order.id());
        }
        outbox.append(
                new OrderRefundRequested(order.id(), order.paidAttemptId(), order.totalMinor(), refundReason),
                now);
    }
}
