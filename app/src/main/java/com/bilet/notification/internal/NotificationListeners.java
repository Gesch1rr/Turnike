package com.bilet.notification.internal;

import com.bilet.messaging.api.MessageEnvelope;
import com.bilet.messaging.api.QueueNames;
import com.bilet.order.api.OrderPaid;
import com.bilet.payment.api.PaymentRefunded;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.converter.MessageConversionException;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Component
class NotificationListeners {

    private static final String ORDER_PAID_TYPE = "order.paid";
    private static final String PAYMENT_REFUNDED_TYPE = "payment.refunded";

    private static final TypeReference<MessageEnvelope<OrderPaid>> ORDER_PAID_ENVELOPE =
            new TypeReference<>() {};
    private static final TypeReference<MessageEnvelope<PaymentRefunded>> PAYMENT_REFUNDED_ENVELOPE =
            new TypeReference<>() {};

    private final JsonMapper jsonMapper;
    private final NotificationSender sender;

    NotificationListeners(JsonMapper jsonMapper, NotificationSender sender) {
        this.jsonMapper = jsonMapper;
        this.sender = sender;
    }

    @RabbitListener(queues = QueueNames.NOTIFICATION_ORDER_PAID)
    void onOrderPaid(Message message) {
        MessageEnvelope<OrderPaid> envelope = decode(message, ORDER_PAID_ENVELOPE, ORDER_PAID_TYPE);
        OrderPaid payload = envelope.payload();
        if (payload.orderId() == null) {
            throw new MessageConversionException("Missing orderId in order.paid payload");
        }
        sender.handleOrderPaid(envelope.id(), payload.orderId());
    }

    @RabbitListener(queues = QueueNames.NOTIFICATION_PAYMENT_REFUNDED)
    void onPaymentRefunded(Message message) {
        MessageEnvelope<PaymentRefunded> envelope = decode(message, PAYMENT_REFUNDED_ENVELOPE, PAYMENT_REFUNDED_TYPE);
        PaymentRefunded payload = envelope.payload();
        if (payload.orderId() == null
                || payload.refundId() == null
                || payload.reason() == null
                || payload.amountMinor() <= 0) {
            throw new MessageConversionException("Invalid payment.refunded payload");
        }
        sender.handlePaymentRefunded(envelope.id(), payload);
    }

    private <T> MessageEnvelope<T> decode(Message message, TypeReference<MessageEnvelope<T>> typeRef, String expectedType) {
        MessageEnvelope<T> envelope;
        try {
            envelope = jsonMapper.readValue(message.getBody(), typeRef);
        } catch (JacksonException e) {
            throw new MessageConversionException("Unparseable message body", e);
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
