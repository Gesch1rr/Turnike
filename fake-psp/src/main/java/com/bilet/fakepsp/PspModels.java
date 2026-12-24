package com.bilet.fakepsp;

import java.time.Instant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;

enum PaymentStatus {
    PENDING,
    CAPTURED,
    DECLINED,
    CANCELLED
}

record CreatePaymentRequest(
        @NotBlank String merchantReference,
        @Positive long amountMinor,
        @NotBlank String currency,
        @NotBlank String cardToken) {

    @Override
    public String toString() {
        return "CreatePaymentRequest[merchantReference=" + merchantReference
                + ", amountMinor=" + amountMinor
                + ", currency=" + currency + "]";
    }
}

record PaymentResponse(
        String paymentId,
        String merchantReference,
        PaymentStatus status,
        long amountMinor,
        String declineCode) {}

record RefundRequest(
        @NotBlank String merchantReference,
        @Positive long amountMinor) {}

record RefundResponse(
        String refundId,
        String status) {}

record BalanceResponse(
        long capturedMinor,
        long refundedMinor) {}

record WebhookPayload(
        String eventId,
        String type,
        String merchantReference,
        String paymentId,
        long amountMinor,
        Instant occurredAt) {}

record PaymentRecord(
        String paymentId,
        String merchantReference,
        CardToken token,
        PaymentStatus status,
        long amountMinor,
        String declineCode,
        int flakyRefundFailures) {

    PaymentResponse toResponse() {
        return new PaymentResponse(paymentId, merchantReference, status, amountMinor, declineCode);
    }

    PaymentRecord withStatus(PaymentStatus nextStatus) {
        return new PaymentRecord(
                paymentId, merchantReference, token, nextStatus, amountMinor, declineCode, flakyRefundFailures);
    }

    PaymentRecord incrementFlakyFailures() {
        return new PaymentRecord(
                paymentId, merchantReference, token, status, amountMinor, declineCode, flakyRefundFailures + 1);
    }
}

record RefundRecord(String refundId, String merchantReference, long amountMinor) {

    RefundResponse toResponse() {
        return new RefundResponse(refundId, "SUCCEEDED");
    }
}

final class PspException extends RuntimeException {

    private final HttpStatus status;

    PspException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    HttpStatus status() {
        return status;
    }
}
