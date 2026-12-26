package com.bilet.payment.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.InvalidField;
import com.bilet.common.api.RetryingTransaction;
import com.bilet.order.api.OrderPaymentApi;
import com.bilet.order.api.OrderQueryApi;
import com.bilet.order.api.OrderView;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    record PaymentStartOutcome(int httpStatus, StartPaymentResponse body) {}

    private sealed interface InitResult {
        record Existing(StartPaymentResponse response, boolean terminal) implements InitResult {}
        record Created(UUID attemptId, long amountMinor) implements InitResult {}
    }

    private final PaymentProperties properties;
    private final RetryingTransaction retryingTx;
    private final OrderPaymentApi orderPaymentApi;
    private final OrderQueryApi orderQueryApi;
    private final PaymentAttemptRepository attemptRepository;
    private final PspClient pspClient;
    private final PaymentResultApplier resultApplier;
    private final PaymentMetrics metrics;
    private final Clock clock;
    private final Semaphore pspPermits;

    PaymentService(
            PaymentProperties properties,
            RetryingTransaction retryingTx,
            OrderPaymentApi orderPaymentApi,
            OrderQueryApi orderQueryApi,
            PaymentAttemptRepository attemptRepository,
            PspClient pspClient,
            PaymentResultApplier resultApplier,
            PaymentMetrics metrics,
            Clock clock) {
        this.properties = properties;
        this.retryingTx = retryingTx;
        this.orderPaymentApi = orderPaymentApi;
        this.orderQueryApi = orderQueryApi;
        this.attemptRepository = attemptRepository;
        this.pspClient = pspClient;
        this.resultApplier = resultApplier;
        this.metrics = metrics;
        this.clock = clock;
        this.pspPermits = new Semaphore(properties.maxConcurrentPspCalls());
    }

    PaymentStartOutcome startPayment(UUID userId, UUID orderId, String idempotencyKey, String cardToken) {
        validateIdempotencyKey(idempotencyKey);
        if (!pspPermits.tryAcquire()) {
            throw new ApiException(ErrorCode.PAYMENT_UNAVAILABLE);
        }
        try {
            String requestHash = CardTokenHasher.sha256(cardToken);
            Instant now = clock.instant();
            InitResult init = retryingTx.run(ErrorCode.BUSY, () ->
                    initializeAttempt(userId, orderId, idempotencyKey, requestHash, now));

            if (init instanceof InitResult.Existing existing) {
                return new PaymentStartOutcome(existing.terminal() ? 201 : 202, existing.response());
            }

            InitResult.Created created = (InitResult.Created) init;
            metrics.attemptStatusChanged(PaymentAttemptStatus.INITIATED);
            PspClient.PspPaymentResponse pspResponse;
            try {
                pspResponse = pspClient.createPayment(created.attemptId(), created.amountMinor(), cardToken);
            } catch (PspClient.PspUnavailableException ex) {
                log.warn("PSP createPayment unavailable attemptId={} orderId={}", created.attemptId(), orderId);
                return readCurrentOutcome(created.attemptId(), orderId);
            }

            ApplyResultView applied = resultApplier.applyResult(
                    PspPaymentResult.from(created.attemptId(), pspResponse),
                    clock.instant());
            int status = applied.attemptStatus().isTerminal() ? 201 : 202;
            return new PaymentStartOutcome(status, new StartPaymentResponse(
                    created.attemptId(),
                    applied.attemptStatus().name(),
                    applied.declineCode(),
                    applied.orderStatus().name()));
        } finally {
            pspPermits.release();
        }
    }

    PaymentListResponse listPayments(UUID userId, UUID orderId) {
        OrderView order = orderQueryApi.get(orderId);
        if (!order.userId().equals(userId)) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        return new PaymentListResponse(attemptRepository.findByOrder(orderId));
    }

    private InitResult initializeAttempt(
            UUID userId,
            UUID orderId,
            String clientKey,
            String requestHash,
            Instant now) {
        OrderView order = orderPaymentApi.lock(orderId);
        if (!order.userId().equals(userId)) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        Optional<PaymentAttemptRow> existingOpt = attemptRepository.findByOrderAndKey(orderId, clientKey);
        if (existingOpt.isPresent()) {
            PaymentAttemptRow existing = existingOpt.get();
            if (!existing.requestHash().equals(requestHash)) {
                throw new ApiException(ErrorCode.IDEMPOTENCY_KEY_REUSED);
            }
            StartPaymentResponse body = new StartPaymentResponse(
                    existing.id(),
                    existing.status().name(),
                    existing.declineCode(),
                    order.status().name());
            return new InitResult.Existing(body, existing.status().isTerminal());
        }
        orderPaymentApi.requirePayable(orderId, now);
        PaymentAttemptRepository.AttemptCounts counts = attemptRepository.countForOrder(orderId);
        if (counts.open() > 0) {
            throw new ApiException(ErrorCode.PAYMENT_IN_PROGRESS);
        }
        if (counts.total() >= properties.maxAttemptsPerOrder()) {
            throw new ApiException(ErrorCode.TOO_MANY_PAYMENT_ATTEMPTS);
        }
        UUID attemptId = UUID.randomUUID();
        Instant nextCheckAt = now.plus(properties.reconcileRetryDelays().getFirst());
        attemptRepository.insert(attemptId, orderId, clientKey, requestHash, order.totalMinor(), nextCheckAt, now);
        return new InitResult.Created(attemptId, order.totalMinor());
    }

    private PaymentStartOutcome readCurrentOutcome(UUID attemptId, UUID orderId) {
        return retryingTx.run(ErrorCode.BUSY, () -> {
            OrderView order = orderPaymentApi.lock(orderId);
            PaymentAttemptRow attempt = attemptRepository.findById(attemptId).orElseThrow();
            int httpStatus = attempt.status().isTerminal() ? 201 : 202;
            return new PaymentStartOutcome(httpStatus, new StartPaymentResponse(
                    attemptId, attempt.status().name(), attempt.declineCode(), order.status().name()));
        });
    }

    private static void validateIdempotencyKey(String key) {
        if (key == null || key.isBlank()) {
            throw new ApiException(ErrorCode.IDEMPOTENCY_KEY_REQUIRED);
        }
        if (key.length() < 8 || key.length() > 64) {
            throw new ApiException(
                    ErrorCode.VALIDATION_FAILED,
                    Map.of("errors", List.of(new InvalidField("Idempotency-Key", "length must be between 8 and 64"))));
        }
    }
}
