package com.bilet.order.internal;

import com.bilet.order.api.OrderStatus;
import com.bilet.ticketing.api.TicketView;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

final class OrderDtos {

    private OrderDtos() {}

    record CreateOrderRequest(UUID holdId) {}

    record CancelOrderRequest(OrderStatus expectedStatus) {}

    record OrderItemResponse(String seatLabel, long priceMinor) {}

    record OrderResponse(
            UUID orderId,
            UUID eventId,
            OrderStatus status,
            long totalMinor,
            String currency,
            Instant paymentDeadline,
            long remainingSeconds,
            List<OrderItemResponse> items
    ) {}

    record OrderSummaryResponse(
            UUID orderId,
            UUID eventId,
            OrderStatus status,
            long totalMinor,
            Instant createdAt
    ) {}

    record OrderPageResponse(List<OrderSummaryResponse> items, @Nullable String nextCursor) {}

    record CancelOrderResponse(UUID orderId, OrderStatus status) {}

    record OrderTicketsResponse(List<TicketView> tickets) {}
}
