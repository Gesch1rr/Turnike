package com.bilet.payment.internal;

import com.bilet.order.api.OrderStatus;
import com.bilet.order.api.RefundReason;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

enum RefundStatus {
    REQUESTED,
    SUCCEEDED,
    MANUAL_REVIEW
}

enum WebhookOutcome {
    APPLIED,
    IGNORED,
    UNKNOWN_REFERENCE
}

record PaymentAttemptRow(
        UUID id,
        UUID orderId,
        String clientKey,
        String requestHash,
        PaymentAttemptStatus status,
        long amountMinor,
        Long capturedMinor,
        String pspPaymentId,
        String declineCode,
        int checkCount,
        Instant nextCheckAt,
        boolean needsReview,
        Instant createdAt) {}

record ReconcileClaim(
        UUID attemptId,
        UUID orderId,
        Instant createdAt,
        int checkCount,
        boolean newlyFlaggedForReview) {}

record RefundRow(
        UUID id,
        UUID attemptId,
        UUID orderId,
        RefundReason reason,
        long amountMinor,
        RefundStatus status,
        int tryCount,
        Instant nextTryAt,
        String lastError) {}

record RefundClaim(
        UUID id,
        UUID attemptId,
        UUID orderId,
        RefundReason reason,
        long amountMinor,
        int tryCount) {}

record StartPaymentResponse(
        UUID attemptId,
        String status,
        @Nullable String declineCode,
        String orderStatus) {}

record PaymentAttemptItem(
        UUID attemptId,
        String status,
        @Nullable String declineCode,
        Instant createdAt) {}

record PaymentListResponse(List<PaymentAttemptItem> attempts) {}

record AdminRefundItem(
        UUID refundId,
        UUID orderId,
        String reason,
        long amountMinor,
        String status,
        int tryCount,
        @Nullable String lastError) {}

record AdminRefundListResponse(List<AdminRefundItem> items) {}

record RetryRefundResponse(UUID refundId, String status) {}

record ApplyResultView(
        WebhookOutcome outcome,
        PaymentAttemptStatus attemptStatus,
        String declineCode,
        OrderStatus orderStatus) {}

record WebhookPayloadDto(
        String eventId,
        String type,
        String merchantReference,
        String paymentId,
        long amountMinor,
        Instant occurredAt,
        String declineCode) {}

record WebhookRecord(
        String eventId,
        String type,
        String merchantReference,
        String rawPayload) {}

record PspPaymentResult(
        UUID attemptId,
        PaymentAttemptStatus status,
        long capturedMinor,
        String pspPaymentId,
        String declineCode) {

    static PspPaymentResult from(UUID attemptId, PspClient.PspPaymentResponse response) {
        return new PspPaymentResult(
                attemptId,
                response.status(),
                response.amountMinor(),
                response.paymentId(),
                response.declineCode());
    }
}
