package com.bilet.notification.internal;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventView;
import com.bilet.identity.api.UserDirectory;
import com.bilet.messaging.api.ProcessedMessages;
import com.bilet.messaging.api.QueueNames;
import com.bilet.order.api.OrderQueryApi;
import com.bilet.order.api.OrderStatus;
import com.bilet.order.api.OrderView;
import com.bilet.payment.api.PaymentRefunded;
import com.bilet.ticketing.api.TicketView;
import com.bilet.ticketing.api.TicketingApi;
import jakarta.mail.internet.MimeMessage;
import java.util.List;
import java.util.UUID;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class NotificationSender {

    private final TransactionTemplate tx;
    private final ProcessedMessages processedMessages;
    private final OrderQueryApi orderQueryApi;
    private final UserDirectory userDirectory;
    private final CatalogApi catalogApi;
    private final TicketingApi ticketingApi;
    private final EmailMessageBuilder emailBuilder;
    private final JavaMailSender mailSender;

    NotificationSender(
            TransactionTemplate tx,
            ProcessedMessages processedMessages,
            OrderQueryApi orderQueryApi,
            UserDirectory userDirectory,
            CatalogApi catalogApi,
            TicketingApi ticketingApi,
            EmailMessageBuilder emailBuilder,
            JavaMailSender mailSender) {
        this.tx = tx;
        this.processedMessages = processedMessages;
        this.orderQueryApi = orderQueryApi;
        this.userDirectory = userDirectory;
        this.catalogApi = catalogApi;
        this.ticketingApi = ticketingApi;
        this.emailBuilder = emailBuilder;
        this.mailSender = mailSender;
    }

    void handleOrderPaid(UUID messageId, UUID orderId) {
        tx.executeWithoutResult(status -> {
            OrderView order = orderQueryApi.get(orderId);
            if (order.status() != OrderStatus.PAID) {
                return;
            }
            if (!processedMessages.markIfNew(QueueNames.NOTIFICATION_ORDER_PAID, messageId)) {
                return;
            }
            String recipient = userDirectory.emailOf(order.userId());
            EventView event = catalogApi.get(order.eventId());
            List<TicketView> tickets = ticketingApi.findByOrder(order.id());
            MimeMessage message = emailBuilder.buildTicketEmail(recipient, order, event, tickets);
            mailSender.send(message);
        });
    }

    void handlePaymentRefunded(UUID messageId, PaymentRefunded refund) {
        tx.executeWithoutResult(status -> {
            OrderView order = orderQueryApi.get(refund.orderId());
            if (!processedMessages.markIfNew(QueueNames.NOTIFICATION_PAYMENT_REFUNDED, messageId)) {
                return;
            }
            String recipient = userDirectory.emailOf(order.userId());
            EventView event = catalogApi.get(order.eventId());
            MimeMessage message = emailBuilder.buildRefundEmail(recipient, order, event, refund);
            mailSender.send(message);
        });
    }
}
