package com.bilet.order.internal;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventStatus;
import com.bilet.catalog.api.EventView;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.InvalidField;
import com.bilet.common.api.RetryingTransaction;
import com.bilet.inventory.api.HeldSeat;
import com.bilet.inventory.api.HoldStatus;
import com.bilet.inventory.api.HoldView;
import com.bilet.inventory.api.InventoryApi;
import com.bilet.order.api.CloseReason;
import com.bilet.order.api.OrderStatus;
import com.bilet.order.api.RefundReason;
import com.bilet.order.internal.OrderDtos.CancelOrderRequest;
import com.bilet.order.internal.OrderDtos.CancelOrderResponse;
import com.bilet.order.internal.OrderDtos.CreateOrderRequest;
import com.bilet.order.internal.OrderDtos.OrderItemResponse;
import com.bilet.order.internal.OrderDtos.OrderPageResponse;
import com.bilet.order.internal.OrderDtos.OrderResponse;
import com.bilet.order.internal.OrderDtos.OrderSummaryResponse;
import com.bilet.order.internal.OrderDtos.OrderTicketsResponse;
import com.bilet.order.internal.OrderRepository.NewOrder;
import com.bilet.order.internal.OrderRepository.OrderItemRow;
import com.bilet.order.internal.OrderRepository.OrderRow;
import com.bilet.ticketing.api.TicketingApi;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class OrderService {

    private static final int DEFAULT_PAGE_LIMIT = 20;
    private static final int MAX_PAGE_LIMIT = 100;

    private final OrderRepository orderRepository;
    private final OrderQueryRepository queryRepository;
    private final OrderTransitionHelper transitionHelper;
    private final InventoryApi inventoryApi;
    private final CatalogApi catalogApi;
    private final TicketingApi ticketingApi;
    private final RetryingTransaction retryingTransaction;
    private final OrderProperties properties;
    private final Clock clock;

    OrderService(
            OrderRepository orderRepository,
            OrderQueryRepository queryRepository,
            OrderTransitionHelper transitionHelper,
            InventoryApi inventoryApi,
            CatalogApi catalogApi,
            TicketingApi ticketingApi,
            RetryingTransaction retryingTransaction,
            OrderProperties properties,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.queryRepository = queryRepository;
        this.transitionHelper = transitionHelper;
        this.inventoryApi = inventoryApi;
        this.catalogApi = catalogApi;
        this.ticketingApi = ticketingApi;
        this.retryingTransaction = retryingTransaction;
        this.properties = properties;
        this.clock = clock;
    }

    CreateOrderResult createOrder(UUID userId, CreateOrderRequest request) {
        if (request == null || request.holdId() == null) {
            throw validationError("holdId", "required");
        }
        UUID holdId = request.holdId();
        Instant now = clock.instant();
        return retryingTransaction.run(ErrorCode.BUSY, () -> {
            HoldView hold = inventoryApi.lockHold(holdId, userId);
            Optional<OrderRow> existing = orderRepository.findByHoldId(holdId);
            if (existing.isPresent()) {
                OrderRow order = existing.get();
                List<OrderItemRow> items = orderRepository.findItemsByOrderId(order.id());
                return new CreateOrderResult(toResponse(order, items, now), false);
            }
            if (hold.status() != HoldStatus.ACTIVE || !hold.expiresAt().isAfter(now)) {
                throw new ApiException(ErrorCode.HOLD_EXPIRED);
            }
            EventView event = catalogApi.get(hold.eventId());
            if (event.status() != EventStatus.PUBLISHED) {
                throw new ApiException(ErrorCode.EVENT_NOT_ON_SALE);
            }
            List<HeldSeat> seats = inventoryApi.bindToOrder(holdId, now).stream()
                    .sorted(Comparator.comparingLong(HeldSeat::seatId))
                    .toList();
            long totalMinor = OrderPolicy.computeTotalMinor(seats);
            Instant deadline = OrderPolicy.computePaymentDeadline(hold.expiresAt(), now, properties.minPaymentWindow());
            UUID orderId = UUID.randomUUID();
            orderRepository.insertOrder(new NewOrder(orderId, userId, hold.eventId(), holdId, totalMinor, deadline, now));
            orderRepository.insertOrderItems(orderId, seats);
            List<OrderItemResponse> itemResponses = seats.stream()
                    .map(s -> new OrderItemResponse(s.label(), s.priceMinor()))
                    .toList();
            OrderResponse response = new OrderResponse(
                    orderId,
                    hold.eventId(),
                    OrderStatus.PENDING_PAYMENT,
                    totalMinor,
                    "TRY",
                    deadline,
                    OrderPolicy.remainingSeconds(deadline, now, OrderStatus.PENDING_PAYMENT),
                    itemResponses);
            return new CreateOrderResult(response, true);
        });
    }

    OrderResponse getOrder(UUID userId, UUID orderId) {
        OrderRow order = orderRepository.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        List<OrderItemRow> items = orderRepository.findItemsByOrderId(orderId);
        return toResponse(order, items, clock.instant());
    }

    OrderPageResponse listOrders(UUID userId, String rawCursor, Integer rawLimit) {
        int limit = validateLimit(rawLimit);
        OrderCursor cursor = OrderCursor.decode(rawCursor);
        List<OrderRow> rows = queryRepository.findPageByUser(userId, cursor, limit + 1);
        String nextCursor = rows.size() > limit
                ? OrderCursor.encode(rows.get(limit - 1).createdAt(), rows.get(limit - 1).id())
                : null;
        List<OrderSummaryResponse> items = rows.stream()
                .limit(limit)
                .map(r -> new OrderSummaryResponse(r.id(), r.eventId(), r.status(), r.totalMinor(), r.createdAt()))
                .toList();
        return new OrderPageResponse(items, nextCursor);
    }

    CancelOrderResponse cancelOrder(UUID userId, UUID orderId, CancelOrderRequest request) {
        if (request == null
                || (request.expectedStatus() != OrderStatus.PENDING_PAYMENT
                        && request.expectedStatus() != OrderStatus.PAID)) {
            throw validationError("expectedStatus", "must be PENDING_PAYMENT or PAID");
        }
        OrderStatus expected = request.expectedStatus();
        Instant now = clock.instant();
        return retryingTransaction.run(ErrorCode.BUSY, () -> {
            OrderRow order = orderRepository.lockByIdAndUserId(orderId, userId)
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
            if (expected == OrderStatus.PENDING_PAYMENT && order.status() == OrderStatus.CANCELLED) {
                return new CancelOrderResponse(order.id(), order.status());
            }
            if (expected == OrderStatus.PAID
                    && (order.status() == OrderStatus.REFUND_PENDING || order.status() == OrderStatus.REFUNDED)) {
                return new CancelOrderResponse(order.id(), order.status());
            }
            if (order.status() != expected) {
                throw new ApiException(ErrorCode.ORDER_STATE_CHANGED, Map.of("orderStatus", order.status().name()));
            }
            if (order.status() == OrderStatus.PENDING_PAYMENT) {
                transitionHelper.closePendingOrder(order, OrderStatus.CANCELLED, CloseReason.USER_CANCELLED, now);
                return new CancelOrderResponse(order.id(), OrderStatus.CANCELLED);
            }
            EventView event = catalogApi.get(order.eventId());
            OrderPolicy.requireRefundWindowOpen(event.startsAt(), now, properties.refundCutoff());
            transitionHelper.startPaidRefund(order, CloseReason.USER_CANCELLED, RefundReason.USER_CANCELLED, false, now);
            return new CancelOrderResponse(order.id(), OrderStatus.REFUND_PENDING);
        });
    }

    OrderTicketsResponse getOrderTickets(UUID userId, UUID orderId) {
        orderRepository.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        return new OrderTicketsResponse(ticketingApi.findByOrder(orderId));
    }

    private static OrderResponse toResponse(OrderRow order, List<OrderItemRow> items, Instant now) {
        List<OrderItemResponse> itemResponses = items.stream()
                .map(i -> new OrderItemResponse(i.seatLabel(), i.priceMinor()))
                .toList();
        return new OrderResponse(
                order.id(),
                order.eventId(),
                order.status(),
                order.totalMinor(),
                order.currency(),
                order.paymentDeadline(),
                OrderPolicy.remainingSeconds(order.paymentDeadline(), now, order.status()),
                itemResponses);
    }

    private static int validateLimit(Integer rawLimit) {
        if (rawLimit == null) {
            return DEFAULT_PAGE_LIMIT;
        }
        if (rawLimit < 1 || rawLimit > MAX_PAGE_LIMIT) {
            throw validationError("limit", "must be between 1 and 100");
        }
        return rawLimit;
    }

    private static ApiException validationError(String field, String message) {
        return new ApiException(ErrorCode.VALIDATION_FAILED, Map.of("errors", List.of(new InvalidField(field, message))));
    }

    record CreateOrderResult(OrderResponse response, boolean created) {}
}
