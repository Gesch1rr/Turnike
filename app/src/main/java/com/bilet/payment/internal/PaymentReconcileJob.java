package com.bilet.payment.internal;

import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class PaymentReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(PaymentReconcileJob.class);
    private static final String JOB_NAME = "PaymentReconcileJob";

    private final PaymentProperties properties;
    private final RetryingTransaction retryingTx;
    private final PaymentAttemptRepository attemptRepository;
    private final PspClient pspClient;
    private final PaymentResultApplier resultApplier;
    private final PaymentMetrics metrics;
    private final Clock clock;

    PaymentReconcileJob(
            PaymentProperties properties,
            RetryingTransaction retryingTx,
            PaymentAttemptRepository attemptRepository,
            PspClient pspClient,
            PaymentResultApplier resultApplier,
            PaymentMetrics metrics,
            Clock clock) {
        this.properties = properties;
        this.retryingTx = retryingTx;
        this.attemptRepository = attemptRepository;
        this.pspClient = pspClient;
        this.resultApplier = resultApplier;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.jobs.payment-reconcile.interval}")
    void scheduled() {
        runOnce(clock.instant());
    }

    void runOnce(Instant now) {
        int batchSize = properties.pspBatchSize();
        while (true) {
            List<ReconcileClaim> batch = retryingTx.run(ErrorCode.BUSY, () ->
                    attemptRepository.claimDueForReconcile(
                            now,
                            batchSize,
                            properties.reconcileRetryDelays(),
                            properties.reconcileNeedsReviewAfter(),
                            properties.reconcileReviewInterval()));
            if (batch.isEmpty()) {
                return;
            }
            for (ReconcileClaim claim : batch) {
                if (claim.newlyFlaggedForReview()) {
                    metrics.paymentNeedsReview();
                }
            }
            AtomicInteger answered = new AtomicInteger();
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                for (ReconcileClaim claim : batch) {
                    pool.submit(() -> reconcileOne(claim, now, answered));
                }
            }
            if (batch.size() < batchSize || answered.get() == 0) {
                return;
            }
        }
    }

    private void reconcileOne(ReconcileClaim claim, Instant now, AtomicInteger answered) {
        try {
            Optional<PspClient.PspPaymentResponse> statusOpt = pspClient.getPaymentByReference(claim.attemptId());
            answered.incrementAndGet();
            PspClient.PspPaymentResponse response;
            if (statusOpt.isPresent()) {
                response = statusOpt.get();
            } else {
                if (now.isBefore(claim.createdAt().plus(properties.reconcileUnknownCancelAfter()))) {
                    return;
                }
                response = pspClient.cancelPayment(claim.attemptId());
            }
            resultApplier.applyResult(PspPaymentResult.from(claim.attemptId(), response), now);
        } catch (PspClient.PspUnavailableException ex) {
            metrics.jobFailed(JOB_NAME);
            log.warn("Reconcile PSP unavailable attemptId={} reason={}", claim.attemptId(), ex.getMessage());
        } catch (Exception ex) {
            metrics.jobFailed(JOB_NAME);
            log.warn("Reconcile failed attemptId={} reason={}", claim.attemptId(), ex.getClass().getSimpleName());
        }
    }
}
