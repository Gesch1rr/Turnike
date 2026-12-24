package com.bilet.fakepsp;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
class PaymentStore {

    private static final String DECLINE_INSUFFICIENT_FUNDS = "insufficient_funds";
    private static final int FLAKY_REFUND_FAILURES = 3;
    private static final long WRONG_AMOUNT_DIFF_MINOR = 100L;

    private final FakePspProperties properties;
    private final WebhookDispatcher webhookDispatcher;
    private final ConcurrentHashMap<String, PaymentRecord> payments = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, RefundRecord> refunds = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    PaymentStore(FakePspProperties properties, WebhookDispatcher webhookDispatcher) {
        this.properties = properties;
        this.webhookDispatcher = webhookDispatcher;
    }

    PaymentResponse createPayment(CreatePaymentRequest request) {
        CardToken token = CardToken.fromValue(request.cardToken());
        if (token == CardToken.TOK_TIMEOUT_LOST) {
            PaymentRecord existing = payments.get(request.merchantReference());
            if (existing != null) {
                return existing.toResponse();
            }
            sleep(properties.delays().timeoutLost());
            throw new PspException(HttpStatus.GATEWAY_TIMEOUT, "Payment timed out");
        }

        boolean[] created = {false};
        PaymentRecord record = payments.compute(request.merchantReference(), (ref, existing) -> {
            if (existing != null) {
                return existing;
            }
            created[0] = true;
            return newRecord(ref, request.amountMinor(), token);
        });

        if (created[0]) {
            handleSideEffects(token, record);
        }
        return record.toResponse();
    }

    PaymentResponse getPayment(String merchantReference) {
        PaymentRecord record = payments.get(merchantReference);
        if (record == null) {
            throw new PspException(HttpStatus.NOT_FOUND, "Payment not found");
        }
        return record.toResponse();
    }

    PaymentResponse cancelPayment(String merchantReference) {
        boolean[] rejectLateOk = {false};
        boolean[] cancelledPending = {false};
        PaymentRecord record = payments.compute(merchantReference, (ref, existing) -> {
            if (existing == null) {
                return new PaymentRecord(newId("pay_"), ref, null, PaymentStatus.CANCELLED, 0L, null, 0);
            }
            if (existing.status() == PaymentStatus.PENDING) {
                if (existing.token() == CardToken.TOK_LATE_OK) {
                    rejectLateOk[0] = true;
                    return existing;
                }
                cancelledPending[0] = true;
                return existing.withStatus(PaymentStatus.CANCELLED);
            }
            return existing;
        });

        if (rejectLateOk[0]) {
            throw new PspException(HttpStatus.SERVICE_UNAVAILABLE, "Cancel temporarily unavailable");
        }
        if (cancelledPending[0]) {
            webhookDispatcher.sendAsync("payment.cancelled", record);
        }
        return record.toResponse();
    }

    RefundResponse createRefund(String idempotencyKey, RefundRequest request) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new PspException(HttpStatus.BAD_REQUEST, "Idempotency-Key header is required");
        }
        RefundRecord existingRefund = refunds.get(idempotencyKey);
        if (existingRefund != null) {
            return existingRefund.toResponse();
        }

        PaymentRecord payment = payments.get(request.merchantReference());
        if (payment == null) {
            throw new PspException(HttpStatus.NOT_FOUND, "Payment not found");
        }
        if (payment.status() != PaymentStatus.CAPTURED) {
            throw new PspException(HttpStatus.CONFLICT, "Payment is not captured");
        }
        if (request.amountMinor() > payment.amountMinor()) {
            throw new PspException(HttpStatus.BAD_REQUEST, "Refund amount exceeds captured amount");
        }
        if (payment.token() == CardToken.TOK_REFUND_DEAD) {
            throw new PspException(HttpStatus.INTERNAL_SERVER_ERROR, "Refund failed");
        }

        RefundRecord refund = refunds.compute(idempotencyKey, (key, existing) -> {
            if (existing != null) {
                return existing;
            }
            if (payment.token() == CardToken.TOK_REFUND_FLAKY && consumeFlakyFailure(request.merchantReference())) {
                return null;
            }
            return new RefundRecord(newId("ref_"), request.merchantReference(), request.amountMinor());
        });

        if (refund == null) {
            throw new PspException(HttpStatus.INTERNAL_SERVER_ERROR, "Refund temporarily failed");
        }
        return refund.toResponse();
    }

    BalanceResponse balance() {
        long captured = 0L;
        for (PaymentRecord record : payments.values()) {
            if (record.status() == PaymentStatus.CAPTURED) {
                captured = Math.addExact(captured, record.amountMinor());
            }
        }
        long refunded = 0L;
        for (RefundRecord refund : refunds.values()) {
            refunded = Math.addExact(refunded, refund.amountMinor());
        }
        return new BalanceResponse(captured, refunded);
    }

    private PaymentRecord newRecord(String ref, long amountMinor, CardToken token) {
        return switch (token) {
            case TOK_DECLINED -> new PaymentRecord(
                    newId("pay_"), ref, token, PaymentStatus.DECLINED, amountMinor, DECLINE_INSUFFICIENT_FUNDS, 0);
            case TOK_ASYNC_OK, TOK_LATE_OK -> new PaymentRecord(
                    newId("pay_"), ref, token, PaymentStatus.PENDING, amountMinor, null, 0);
            case TOK_WRONG_AMOUNT -> new PaymentRecord(
                    newId("pay_"), ref, token, PaymentStatus.CAPTURED,
                    Math.max(0L, amountMinor - WRONG_AMOUNT_DIFF_MINOR), null, 0);
            default -> new PaymentRecord(
                    newId("pay_"), ref, token, PaymentStatus.CAPTURED, amountMinor, null, 0);
        };
    }

    private void handleSideEffects(CardToken token, PaymentRecord record) {
        switch (token) {
            case TOK_OK, TOK_WRONG_AMOUNT, TOK_REFUND_FLAKY, TOK_REFUND_DEAD ->
                    webhookDispatcher.sendAsync("payment.captured", record);
            case TOK_DECLINED -> webhookDispatcher.sendAsync("payment.declined", record);
            case TOK_DUP_WEBHOOK -> webhookDispatcher.sendDuplicateCapturedAsync(record);
            case TOK_OUT_OF_ORDER -> webhookDispatcher.sendOutOfOrderAsync(record);
            case TOK_ASYNC_OK -> scheduleDelayedCapture(record.merchantReference(), properties.delays().asyncOk());
            case TOK_LATE_OK -> scheduleDelayedCapture(record.merchantReference(), properties.delays().lateOk());
            case TOK_TIMEOUT_OK -> {
                Duration delay = properties.delays().timeoutOk();
                webhookDispatcher.sendDelayedAsync("payment.captured", record, delay);
                sleep(delay);
            }
            case TOK_NO_WEBHOOK, TOK_TIMEOUT_LOST -> {}
        }
    }

    private void scheduleDelayedCapture(String merchantReference, Duration delay) {
        executor.submit(() -> {
            if (!sleep(delay)) {
                return;
            }
            PaymentRecord[] captured = {null};
            payments.computeIfPresent(merchantReference, (ref, existing) -> {
                if (existing.status() != PaymentStatus.PENDING) {
                    return existing;
                }
                PaymentRecord next = existing.withStatus(PaymentStatus.CAPTURED);
                captured[0] = next;
                return next;
            });
            if (captured[0] != null) {
                webhookDispatcher.sendAsync("payment.captured", captured[0]);
            }
        });
    }

    private boolean consumeFlakyFailure(String merchantReference) {
        boolean[] failed = {false};
        payments.computeIfPresent(merchantReference, (ref, existing) -> {
            if (existing.flakyRefundFailures() < FLAKY_REFUND_FAILURES) {
                failed[0] = true;
                return existing.incrementFlakyFailures();
            }
            return existing;
        });
        return failed[0];
    }

    private static String newId(String prefix) {
        return prefix + UUID.randomUUID();
    }

    private static boolean sleep(Duration delay) {
        if (!delay.isPositive()) {
            return true;
        }
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
