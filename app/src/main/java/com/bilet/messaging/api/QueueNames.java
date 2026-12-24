package com.bilet.messaging.api;

public final class QueueNames {
    public static final String EXCHANGE = "bilet.events";
    public static final String DLQ_SUFFIX = ".dlq";

    public static final String ORDER_EVENT_CANCELLED = "order.event-cancelled";
    public static final String PAYMENT_ORDER_CLOSED = "payment.order-closed";
    public static final String PAYMENT_REFUND_REQUESTED = "payment.refund-requested";
    public static final String NOTIFICATION_ORDER_PAID = "notification.order-paid";
    public static final String NOTIFICATION_PAYMENT_REFUNDED = "notification.payment-refunded";

    private QueueNames() {}
}
