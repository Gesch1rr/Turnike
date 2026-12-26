package com.bilet.payment.internal;

import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
import com.bilet.messaging.api.MessageEnvelope;
import com.bilet.messaging.api.QueueNames;
import com.bilet.order.api.OrderClosed;
import com.bilet.order.api.OrderPaymentApi;
import com.bilet.order.api.OrderRefundRequested;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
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
class PaymentListeners {

    private static final Logger log = LoggerFactory.getLogger(PaymentListeners.class);
    private static final String ORDER_CLOSED_TYPE = "order.closed";
    private static final String REFUND_REQUESTED_TYPE = "order.refund-requested";

    private static final TypeReference<MessageEnvelope<OrderClosed>> ORDER_CLOSED_ENVELOPE =
            new TypeReference<>() {};
    private static final TypeReference<MessageEnvelope<OrderRefundRequested>> REFUND_REQUESTED_ENVELOPE =
            new TypeReference<>() {};

    private final JsonMapper jsonMapper;
    private final PaymentAttemptRepository attemptRepository;
    private final RefundRepository refundRepository;
    private final OrderPaymentApi orderPaymentApi;
    private final RetryingTransaction retryingTx;
    private final PspClient pspClient;
    private final PaymentResultApplier resultApplier;
    private final PaymentMetrics metrics;
    private final Clock clock;

    PaymentListeners(
            JsonMapper jsonMapper,
            PaymentAttemptRepository attemptRepository,
            RefundRepository refundRepository,
            OrderPaymentApi orderPaymentApi,
            RetryingTransaction retryingTx,
            PspClient pspClient,
            PaymentResultApplier resultApplier,
            PaymentMetrics metrics,
            Clock clock) {
        this.jsonMapper = jsonMapper;
        this.attemptRepository = attemptRepository;
        this.refundRepository = refundRepository;
        this.orderPaymentApi = orderPaymentApi;
        this.retryingTx = retryingTx;
        this.pspClient = pspClient;
        this.resultApplier = resultApplier;
        this.metrics = metrics;
        this.clock = clock;
    }

    @RabbitListener(queues = QueueNames.PAYMENT_ORDER_CLOSED)
    void onOrderClosed(Message message) {
        MessageEnvelope<OrderClosed> envelope = decode(message, ORDER_CLOSED_ENVELOPE, ORDER_CLOSED_TYPE);
        OrderClosed payload = envelope.payload();
        if (payload.orderId() == null) {
            throw new MessageConversionException("Missing orderId in order.closed payload");
        }
        processOrderClosed(payload.orderId(), clock.instant());
    }

    @RabbitListener(queues = QueueNames.PAYMENT_REFUND_REQUESTED)
    void onRefundRequested(Message message) {
        MessageEnvelope<OrderRefundRequested> envelope =
                decode(message, REFUND_REQUESTED_ENVELOPE, REFUND_REQUESTED_TYPE);
        OrderRefundRequested payload = envelope.payload();
        if (payload.orderId() == null
                || payload.attemptId() == null
                || payload.reason() == null
                || payload.amountMinor() <= 0) {
            throw new MessageConversionException("Invalid order.refund-requested payload");
        }
        processRefundRequested(payload, clock.instant());
    }

    void processOrderClosed(UUID orderId, Instant now) {
        Optional<UUID> openAttemptId = attemptRepository.findOpenAttemptId(orderId);
        if (openAttemptId.isEmpty()) {
            return;
        }
        UUID attemptId = openAttemptId.get();
        PspClient.PspPaymentResponse response;
        try {
            response = pspClient.cancelPayment(attemptId);
        } catch (PspClient.PspUnavailableException ex) {
            log.warn("PSP cancel failed on order.closed orderId={} attemptId={}", orderId, attemptId);
            return;
        }
        resultApplier.applyResult(PspPaymentResult.from(attemptId, response), now);
    }

    void processRefundRequested(OrderRefundRequested payload, Instant now) {
        Boolean created = retryingTx.run(ErrorCode.BUSY, () -> {
            orderPaymentApi.lock(payload.orderId());
            return refundRepository.insertIfAbsent(
                    UUID.randomUUID(),
                    payload.attemptId(),
                    payload.orderId(),
                    payload.reason(),
                    payload.amountMinor(),
                    now);
        });
        if (Boolean.TRUE.equals(created)) {
            metrics.refundCreated(payload.reason());
        }
    }

    private <T> MessageEnvelope<T> decode(
            Message message,
            TypeReference<MessageEnvelope<T>> typeRef,
            String expectedType) {
        MessageEnvelope<T> envelope;
        try {
            envelope = jsonMapper.readValue(message.getBody(), typeRef);
        } catch (JacksonException ex) {
            throw new MessageConversionException("Unparseable message body", ex);
        }
        if (envelope == null
                || envelope.id() == null
                || !expectedType.equals(envelope.type())
                || envelope.payload() == null) {
            throw new MessageConversionException("Invalid message envelope");
        }
        return envelope;
    }
}
