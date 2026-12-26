package com.bilet.payment.internal;

import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
import com.bilet.common.api.SeatConflictException;
import com.bilet.order.api.ConfirmResult;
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
class PaymentResultApplier {

    private static final Logger log = LoggerFactory.getLogger(PaymentResultApplier.class);

    private record AmountMismatch(UUID orderId, long expectedMinor, long capturedMinor) {}

    private record TxApplyResult(
            ApplyResultView view,
            PaymentAttemptStatus changedStatus,
            RefundReason createdRefundReason,
            AmountMismatch amountMismatch) {
        static TxApplyResult noSideEffects(ApplyResultView view) {
            return new TxApplyResult(view, null, null, null);
        }
    }

    private final RetryingTransaction retryingTx;
    private final OrderPaymentApi orderPaymentApi;
    private final PaymentAttemptRepository attemptRepository;
    private final RefundRepository refundRepository;
    private final WebhookRepository webhookRepository;
    private final SeatConflictCompensator seatConflictCompensator;
    private final PaymentMetrics metrics;

    PaymentResultApplier(
            RetryingTransaction retryingTx,
            OrderPaymentApi orderPaymentApi,
            PaymentAttemptRepository attemptRepository,
            RefundRepository refundRepository,
            WebhookRepository webhookRepository,
            SeatConflictCompensator seatConflictCompensator,
            PaymentMetrics metrics) {
        this.retryingTx = retryingTx;
        this.orderPaymentApi = orderPaymentApi;
        this.attemptRepository = attemptRepository;
        this.refundRepository = refundRepository;
        this.webhookRepository = webhookRepository;
        this.seatConflictCompensator = seatConflictCompensator;
        this.metrics = metrics;
    }

    ApplyResultView applyResult(PspPaymentResult result, Instant now) {
        return execute(null, result, now);
    }

    ApplyResultView applyWebhook(WebhookRecord webhook, PspPaymentResult result, Instant now) {
        return execute(webhook, result, now);
    }

    private ApplyResultView execute(WebhookRecord webhook, PspPaymentResult result, Instant now) {
        try {
            TxApplyResult txResult = retryingTx.run(ErrorCode.BUSY, () -> runInTx(webhook, result, now));
            recordSideEffects(txResult, result.attemptId());
            return txResult.view();
        } catch (SeatConflictException ex) {
            return seatConflictCompensator.compensate(webhook, result, now);
        }
    }

    private TxApplyResult runInTx(WebhookRecord webhook, PspPaymentResult result, Instant now) {
        if (webhook != null && !webhookRepository.insertIfNew(
                webhook.eventId(), webhook.type(), webhook.merchantReference(), webhook.rawPayload(), now)) {
            return TxApplyResult.noSideEffects(new ApplyResultView(WebhookOutcome.IGNORED, null, null, null));
        }
        TxApplyResult txResult;
        if (result.attemptId() == null) {
            txResult = TxApplyResult.noSideEffects(
                    new ApplyResultView(WebhookOutcome.UNKNOWN_REFERENCE, null, null, null));
        } else if (result.status() == null) {
            txResult = TxApplyResult.noSideEffects(
                    new ApplyResultView(WebhookOutcome.IGNORED, null, null, null));
        } else {
            txResult = applyInTx(result, now);
        }
        if (webhook != null) {
            webhookRepository.updateOutcome(webhook.eventId(), txResult.view().outcome());
        }
        return txResult;
    }

    private TxApplyResult applyInTx(PspPaymentResult result, Instant now) {
        UUID attemptId = result.attemptId();
        Optional<UUID> orderIdOpt = attemptRepository.findOrderIdById(attemptId);
        if (orderIdOpt.isEmpty()) {
            return TxApplyResult.noSideEffects(new ApplyResultView(WebhookOutcome.UNKNOWN_REFERENCE, null, null, null));
        }
        OrderView order = orderPaymentApi.lock(orderIdOpt.get());
        Optional<PaymentAttemptRow> attemptOpt = attemptRepository.lockById(attemptId);
        if (attemptOpt.isEmpty()) {
            return TxApplyResult.noSideEffects(new ApplyResultView(WebhookOutcome.UNKNOWN_REFERENCE, null, null, null));
        }
        PaymentAttemptRow attempt = attemptOpt.get();
        if (attempt.status() == PaymentAttemptStatus.CAPTURED) {
            return TxApplyResult.noSideEffects(
                    new ApplyResultView(WebhookOutcome.IGNORED, attempt.status(), attempt.declineCode(), order.status()));
        }
        if (result.status() == PaymentAttemptStatus.CAPTURED) {
            return applyCaptured(order, result, now);
        }
        return applyNonCaptured(order, attempt, result, now);
    }

    private TxApplyResult applyCaptured(OrderView order, PspPaymentResult result, Instant now) {
        attemptRepository.updateCaptured(result.attemptId(), result.capturedMinor(), result.pspPaymentId(), now);
        ConfirmResult confirmResult = orderPaymentApi.confirm(
                order.id(), result.attemptId(), result.capturedMinor(), now);
        if (confirmResult instanceof ConfirmResult.Confirmed) {
            return new TxApplyResult(
                    new ApplyResultView(WebhookOutcome.APPLIED, PaymentAttemptStatus.CAPTURED, null, OrderStatus.PAID),
                    PaymentAttemptStatus.CAPTURED,
                    null,
                    null);
        }
        return handleRejectedConfirm(order, ((ConfirmResult.Rejected) confirmResult).reason(), result, now);
    }

    private TxApplyResult handleRejectedConfirm(
            OrderView order,
            RefundReason reason,
            PspPaymentResult result,
            Instant now) {
        boolean refundCreated = refundRepository.insertIfAbsent(
                UUID.randomUUID(), result.attemptId(), order.id(), reason, result.capturedMinor(), now);
        RefundReason createdReason = refundCreated ? reason : null;
        AmountMismatch mismatch = reason == RefundReason.AMOUNT_MISMATCH
                ? new AmountMismatch(order.id(), order.totalMinor(), result.capturedMinor())
                : null;
        OrderStatus finalOrderStatus = (reason == RefundReason.EVENT_CANCELLED
                && order.status() == OrderStatus.PENDING_PAYMENT)
                ? OrderStatus.CANCELLED
                : order.status();
        return new TxApplyResult(
                new ApplyResultView(WebhookOutcome.APPLIED, PaymentAttemptStatus.CAPTURED, null, finalOrderStatus),
                PaymentAttemptStatus.CAPTURED,
                createdReason,
                mismatch);
    }

    private TxApplyResult applyNonCaptured(
            OrderView order,
            PaymentAttemptRow attempt,
            PspPaymentResult result,
            Instant now) {
        if (attempt.status() == PaymentAttemptStatus.DECLINED && result.status() == PaymentAttemptStatus.DECLINED
                && attempt.declineCode() == null && result.declineCode() != null) {
            attemptRepository.updateNonCaptured(
                    result.attemptId(), result.status(), result.pspPaymentId(), result.declineCode(), now);
            return TxApplyResult.noSideEffects(
                    new ApplyResultView(WebhookOutcome.APPLIED, result.status(), result.declineCode(), order.status()));
        }
        if (!PaymentStatusTransition.shouldApply(attempt.status(), result.status())) {
            return TxApplyResult.noSideEffects(
                    new ApplyResultView(WebhookOutcome.IGNORED, attempt.status(), attempt.declineCode(), order.status()));
        }
        attemptRepository.updateNonCaptured(
                result.attemptId(), result.status(), result.pspPaymentId(), result.declineCode(), now);
        String finalDecline = result.status() == PaymentAttemptStatus.DECLINED
                ? result.declineCode()
                : attempt.declineCode();
        return new TxApplyResult(
                new ApplyResultView(WebhookOutcome.APPLIED, result.status(), finalDecline, order.status()),
                result.status(),
                null,
                null);
    }

    private void recordSideEffects(TxApplyResult txResult, UUID attemptId) {
        if (txResult.changedStatus() != null) {
            metrics.attemptStatusChanged(txResult.changedStatus());
        }
        if (txResult.amountMismatch() != null) {
            AmountMismatch mismatch = txResult.amountMismatch();
            log.error("Captured amount mismatch orderId={} attemptId={} expected={} captured={}",
                    mismatch.orderId(), attemptId, mismatch.expectedMinor(), mismatch.capturedMinor());
        }
        if (txResult.createdRefundReason() != null) {
            metrics.refundCreated(txResult.createdRefundReason());
        }
    }
}
