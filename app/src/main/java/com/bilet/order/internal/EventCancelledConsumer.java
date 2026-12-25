package com.bilet.order.internal;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventCancelled;
import com.bilet.catalog.api.EventStatus;
import com.bilet.catalog.api.EventView;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
import com.bilet.messaging.api.MessageEnvelope;
import com.bilet.messaging.api.QueueNames;
import com.bilet.order.api.CloseReason;
import com.bilet.order.api.OrderStatus;
import com.bilet.order.api.RefundReason;
import com.bilet.order.internal.OrderRepository.OrderRow;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.converter.MessageConversionException;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Component
class EventCancelledConsumer {

    private static final Logger log = LoggerFactory.getLogger(EventCancelledConsumer.class);
    private static final String EVENT_CANCELLED_TYPE = "event.cancelled";
    private static final int PAGE_SIZE = 100;

    private static final TypeReference<MessageEnvelope<EventCancelled>> ENVELOPE_TYPE =
            new TypeReference<>() {};

    private final JsonMapper jsonMapper;
    private final CatalogApi catalogApi;
    private final OrderRepository orderRepository;
    private final OrderQueryRepository queryRepository;
    private final OrderTransitionHelper transitionHelper;
    private final RetryingTransaction retryingTransaction;
    private final Clock clock;
    private final Counter failedCounter;

    EventCancelledConsumer(
            JsonMapper jsonMapper,
            CatalogApi catalogApi,
            OrderRepository orderRepository,
            OrderQueryRepository queryRepository,
            OrderTransitionHelper transitionHelper,
            RetryingTransaction retryingTransaction,
            Clock clock,
            MeterRegistry meterRegistry
    ) {
        this.jsonMapper = jsonMapper;
        this.catalogApi = catalogApi;
        this.orderRepository = orderRepository;
        this.queryRepository = queryRepository;
        this.transitionHelper = transitionHelper;
        this.retryingTransaction = retryingTransaction;
        this.clock = clock;
        this.failedCounter = meterRegistry.counter("job.failed", "job", "EventCancelledConsumer");
    }

    @RabbitListener(queues = QueueNames.ORDER_EVENT_CANCELLED)
    void onEventCancelled(Message message) {
        MessageEnvelope<EventCancelled> envelope = decode(message);
        handle(envelope.payload().eventId());
    }

    void handle(UUID eventId) {
        EventView event = catalogApi.get(eventId);
        if (event.status() != EventStatus.CANCELLED) {
            return;
        }
        UUID after = null;
        RuntimeException firstFailure = null;
        while (true) {
            List<UUID> ids = queryRepository.findActiveIdsByEvent(eventId, after, PAGE_SIZE);
            if (ids.isEmpty()) {
                break;
            }
            for (UUID orderId : ids) {
                after = orderId;
                try {
                    processOrder(orderId);
                } catch (RuntimeException ex) {
                    failedCounter.increment();
                    log.warn("Event cancellation failed for order {} event {}: {}",
                            orderId, eventId, ex.getClass().getSimpleName());
                    if (firstFailure == null) {
                        firstFailure = ex;
                    }
                }
            }
            if (ids.size() < PAGE_SIZE) {
                break;
            }
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
    }

    private void processOrder(UUID orderId) {
        Instant now = clock.instant();
        retryingTransaction.run(ErrorCode.BUSY, () -> {
            orderRepository.lockById(orderId).ifPresent(order -> cancelOrder(order, now));
            return null;
        });
    }

    private void cancelOrder(OrderRow order, Instant now) {
        if (order.status() == OrderStatus.PENDING_PAYMENT) {
            transitionHelper.closePendingOrder(order, OrderStatus.CANCELLED, CloseReason.EVENT_CANCELLED, now);
        } else if (order.status() == OrderStatus.PAID) {
            transitionHelper.startPaidRefund(order, CloseReason.EVENT_CANCELLED, RefundReason.EVENT_CANCELLED, true, now);
        }
    }

    private MessageEnvelope<EventCancelled> decode(Message message) {
        MessageEnvelope<EventCancelled> envelope;
        try {
            envelope = jsonMapper.readValue(message.getBody(), ENVELOPE_TYPE);
        } catch (JacksonException e) {
            throw new MessageConversionException("Unparseable event.cancelled body", e);
        }
        if (envelope == null
                || envelope.id() == null
                || !EVENT_CANCELLED_TYPE.equals(envelope.type())
                || envelope.payload() == null
                || envelope.payload().eventId() == null) {
            throw new MessageConversionException("Invalid event.cancelled envelope");
        }
        return envelope;
    }
}
