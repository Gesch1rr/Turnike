package com.bilet.order.internal;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventStatus;
import com.bilet.catalog.api.EventView;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.SeatConflictException;
import com.bilet.inventory.api.InventoryApi;
import com.bilet.messaging.api.Outbox;
import com.bilet.order.api.CloseReason;
import com.bilet.order.api.ConfirmResult;
import com.bilet.order.api.OrderPaid;
import com.bilet.order.api.OrderPaymentApi;
import com.bilet.order.api.OrderStatus;
import com.bilet.order.api.OrderView;
import com.bilet.order.api.OverdueOrder;
import com.bilet.order.api.RefundCandidate;
import com.bilet.order.api.RefundReason;
import com.bilet.order.internal.OrderRepository.OrderRow;
import com.bilet.ticketing.api.TicketLine;
import com.bilet.ticketing.api.TicketingApi;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class OrderPaymentApiImpl implements OrderPaymentApi {

    private final OrderRepository orderRepository;
    private final OrderQueryRepository queryRepository;
    private final OrderTransitionHelper transitionHelper;
    private final CatalogApi catalogApi;
    private final InventoryApi inventoryApi;
    private final TicketingApi ticketingApi;
    private final Outbox outbox;

    OrderPaymentApiImpl(
            OrderRepository orderRepository,
            OrderQueryRepository queryRepository,
            OrderTransitionHelper transitionHelper,
            CatalogApi catalogApi,
            InventoryApi inventoryApi,
            TicketingApi ticketingApi,
            Outbox outbox
    ) {
        this.orderRepository = orderRepository;
        this.queryRepository = queryRepository;
        this.transitionHelper = transitionHelper;
        this.catalogApi = catalogApi;
        this.inventoryApi = inventoryApi;
        this.ticketingApi = ticketingApi;
        this.outbox = outbox;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public OrderView lock(UUID orderId) {
        return lockOrder(orderId).toView();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requirePayable(UUID orderId, Instant now) {
        OrderRow order = lockOrder(orderId);
        if (order.status() == OrderStatus.PAID) {
            throw new ApiException(ErrorCode.ORDER_ALREADY_PAID);
        }
        if (order.status() != OrderStatus.PENDING_PAYMENT) {
            throw new ApiException(ErrorCode.ORDER_CLOSED);
        }
        if (!now.isBefore(order.paymentDeadline())) {
            throw new ApiException(ErrorCode.ORDER_EXPIRED);
        }
        EventView event = catalogApi.get(order.eventId());
        if (event.status() != EventStatus.PUBLISHED) {
            throw new ApiException(ErrorCode.EVENT_NOT_ON_SALE);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ConfirmResult confirm(UUID orderId, UUID attemptId, long capturedMinor, Instant now) {
        OrderRow order = lockOrder(orderId);
        if (capturedMinor != order.totalMinor()) {
            return new ConfirmResult.Rejected(RefundReason.AMOUNT_MISMATCH);
        }
        if (order.status() == OrderStatus.PAID
                || order.status() == OrderStatus.REFUND_PENDING
                || order.status() == OrderStatus.REFUNDED) {
            return new ConfirmResult.Rejected(RefundReason.DUPLICATE_PAYMENT);
        }
        if (order.status() == OrderStatus.EXPIRED || order.status() == OrderStatus.CANCELLED) {
            RefundReason reason = order.closeReason() == CloseReason.EVENT_CANCELLED
                    ? RefundReason.EVENT_CANCELLED
                    : RefundReason.LATE_PAYMENT;
            return new ConfirmResult.Rejected(reason);
        }
        EventView event = catalogApi.get(order.eventId());
        if (event.status() == EventStatus.CANCELLED) {
            transitionHelper.closePendingOrder(order, OrderStatus.CANCELLED, CloseReason.EVENT_CANCELLED, now);
            return new ConfirmResult.Rejected(RefundReason.EVENT_CANCELLED);
        }
        inventoryApi.markSold(order.holdId(), now);
        int updated = orderRepository.markPaid(order.id(), attemptId, now);
        if (updated != 1) {
            throw new SeatConflictException("Order could not transition to PAID: " + order.id());
        }
        List<TicketLine> lines = orderRepository.findItemsByOrderId(order.id()).stream()
                .map(i -> new TicketLine(i.id(), i.eventSeatId(), i.seatLabel()))
                .toList();
        ticketingApi.issue(order.id(), order.eventId(), lines, now);
        outbox.append(new OrderPaid(order.id()), now);
        return new ConfirmResult.Confirmed();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void closeForSeatConflict(UUID orderId, Instant now) {
        OrderRow order = lockOrder(orderId);
        if (order.status() == OrderStatus.PENDING_PAYMENT) {
            transitionHelper.closePendingOrder(order, OrderStatus.CANCELLED, CloseReason.SEAT_CONFLICT, now);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean expire(UUID orderId, Instant now) {
        OrderRow order = lockOrder(orderId);
        if (order.status() != OrderStatus.PENDING_PAYMENT) {
            return false;
        }
        transitionHelper.closePendingOrder(order, OrderStatus.EXPIRED, CloseReason.DEADLINE, now);
        return true;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void markRefunded(UUID orderId, UUID attemptId, Instant now) {
        lockOrder(orderId);
        orderRepository.markRefunded(orderId, attemptId, now);
    }

    @Override
    public List<OverdueOrder> findOverdue(Instant now, UUID after, int limit) {
        return queryRepository.findOverdue(now, after, limit);
    }

    @Override
    public List<RefundCandidate> findRefundPending(Instant olderThan, UUID after, int limit) {
        return queryRepository.findRefundPending(olderThan, after, limit);
    }

    private OrderRow lockOrder(UUID orderId) {
        return orderRepository.lockById(orderId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }
}
