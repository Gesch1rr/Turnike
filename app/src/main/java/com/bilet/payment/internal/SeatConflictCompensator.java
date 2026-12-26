package com.bilet.payment.internal;

import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
import com.bilet.order.api.OrderPaymentApi;
import com.bilet.order.api.OrderStatus;
import com.bilet.order.api.OrderView;
import com.bilet.order.api.RefundReason;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
class SeatConflictCompensator {

    private static final Logger log = LoggerFactory.getLogger(SeatConflictCompensator.class);

    private record CompensationResult(
            ApplyResultView view,
            UUID orderId,
            boolean compensated,
            boolean refundCreated) {}

    private final RetryingTransaction retryingTx;
    private final OrderPaymentApi orderPaymentApi;
    private final PaymentAttemptRepository attemptRepository;
    private final RefundRepository refundRepository;
    private final WebhookRepository webhookRepository;
    private final PaymentMetrics metrics;

    SeatConflictCompensator(
            RetryingTransaction retryingTx,
            OrderPaymentApi orderPaymentApi,
            PaymentAttemptRepository attemptRepository,
            RefundRepository refundRepository,
            WebhookRepository webhookRepository,
            PaymentMetrics metrics) {
        this.retryingTx = retryingTx;
        this.orderPaymentApi = orderPaymentApi;
        this.attemptRepository = attemptRepository;
        this.refundRepository = refundRepository;
        this.webhookRepository = webhookRepository;
        this.metrics = metrics;
    }

    ApplyResultView compensate(WebhookRecord webhook, PspPaymentResult result, Instant now) {
        CompensationResult outcome = retryingTx.run(ErrorCode.BUSY, () -> compensateInTx(webhook, result, now));
        if (outcome.compensated()) {
            log.error("Seat conflict during confirmation orderId={} attemptId={}",
                    outcome.orderId(), result.attemptId());
            metrics.attemptStatusChanged(PaymentAttemptStatus.CAPTURED);
            if (outcome.refundCreated()) {
                metrics.refundCreated(RefundReason.SEAT_CONFLICT);
            }
            metrics.invariantViolation();
        }
        return outcome.view();
    }

    private CompensationResult compensateInTx(WebhookRecord webhook, PspPaymentResult result, Instant now) {
        UUID attemptId = result.attemptId();
        Optional<UUID> orderIdOpt = attemptRepository.findOrderIdById(attemptId);
        if (orderIdOpt.isEmpty()) {
            return new CompensationResult(
                    new ApplyResultView(WebhookOutcome.UNKNOWN_REFERENCE, null, null, null), null, false, false);
        }
        UUID orderId = orderIdOpt.get();
        OrderView order = orderPaymentApi.lock(orderId);
        Optional<PaymentAttemptRow> attemptOpt = attemptRepository.lockById(attemptId);
        if (attemptOpt.isEmpty()) {
            return new CompensationResult(
                    new ApplyResultView(WebhookOutcome.UNKNOWN_REFERENCE, null, null, null), orderId, false, false);
        }
        PaymentAttemptRow attempt = attemptOpt.get();
        if (attempt.status() == PaymentAttemptStatus.CAPTURED) {
            recordWebhookIfPresent(webhook, WebhookOutcome.IGNORED, now);
            return new CompensationResult(
                    new ApplyResultView(WebhookOutcome.IGNORED, attempt.status(), attempt.declineCode(), order.status()),
                    orderId, false, false);
        }
        attemptRepository.updateCaptured(attemptId, result.capturedMinor(), result.pspPaymentId(), now);
        boolean refundCreated = refundRepository.insertIfAbsent(
                UUID.randomUUID(), attemptId, orderId, RefundReason.SEAT_CONFLICT, result.capturedMinor(), now);
        orderPaymentApi.closeForSeatConflict(orderId, now);
        recordWebhookIfPresent(webhook, WebhookOutcome.APPLIED, now);
        return new CompensationResult(
                new ApplyResultView(WebhookOutcome.APPLIED, PaymentAttemptStatus.CAPTURED, null, OrderStatus.CANCELLED),
                orderId, true, refundCreated);
    }

    private void recordWebhookIfPresent(WebhookRecord webhook, WebhookOutcome outcome, Instant now) {
        if (webhook != null) {
            webhookRepository.insertWithOutcomeIfAbsent(
                    webhook.eventId(), webhook.type(), webhook.merchantReference(),
                    webhook.rawPayload(), outcome, now);
        }
    }
}
