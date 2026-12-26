package com.bilet.payment.internal;

import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
import com.bilet.messaging.api.Outbox;
import com.bilet.order.api.OrderPaymentApi;
import com.bilet.order.api.OrderStatus;
import com.bilet.order.api.OrderView;
import com.bilet.order.api.RefundCandidate;
import com.bilet.payment.api.PaymentRefunded;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class RefundJob {

    private static final Logger log = LoggerFactory.getLogger(RefundJob.class);
    private static final String JOB_NAME = "RefundJob";
    private static final int PAGE_SIZE = 100;

    private final RefundProperties properties;
    private final RetryingTransaction retryingTx;
    private final OrderPaymentApi orderPaymentApi;
    private final RefundRepository refundRepository;
    private final PspClient pspClient;
    private final Outbox outbox;
    private final PaymentMetrics metrics;
    private final Clock clock;

    RefundJob(
            RefundProperties properties,
            RetryingTransaction retryingTx,
            OrderPaymentApi orderPaymentApi,
            RefundRepository refundRepository,
            PspClient pspClient,
            Outbox outbox,
            PaymentMetrics metrics,
            Clock clock) {
        this.properties = properties;
        this.retryingTx = retryingTx;
        this.orderPaymentApi = orderPaymentApi;
        this.refundRepository = refundRepository;
        this.pspClient = pspClient;
        this.outbox = outbox;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.jobs.refund.interval}")
    void scheduled() {
        runOnce(clock.instant());
    }

    void runOnce(Instant now) {
        sweepMissingRefunds(now);
        processDueRefunds(now);
    }

    private void sweepMissingRefunds(Instant now) {
        Instant olderThan = now.minus(properties.missingRecordAfter());
        UUID after = null;
        List<RefundCandidate> page;
        do {
            page = orderPaymentApi.findRefundPending(olderThan, after, PAGE_SIZE);
            for (RefundCandidate candidate : page) {
                after = candidate.orderId();
                createIfMissing(candidate, now);
            }
        } while (page.size() == PAGE_SIZE);
    }

    private void createIfMissing(RefundCandidate candidate, Instant now) {
        try {
            if (refundRepository.existsByAttemptId(candidate.attemptId())) {
                return;
            }
            boolean created = retryingTx.run(ErrorCode.BUSY, () -> {
                OrderView order = orderPaymentApi.lock(candidate.orderId());
                if (order.status() != OrderStatus.REFUND_PENDING || order.paidAttemptId() == null) {
                    return false;
                }
                return refundRepository.insertIfAbsent(
                        UUID.randomUUID(),
                        candidate.attemptId(),
                        candidate.orderId(),
                        candidate.reason(),
                        candidate.amountMinor(),
                        now);
            });
            if (created) {
                metrics.refundCreated(candidate.reason());
            }
        } catch (Exception ex) {
            metrics.jobFailed(JOB_NAME);
            log.warn("Missing refund sweep failed orderId={} reason={}",
                    candidate.orderId(), ex.getClass().getSimpleName());
        }
    }

    private void processDueRefunds(Instant now) {
        int batchSize = properties.batchSize();
        while (true) {
            List<RefundClaim> batch = retryingTx.run(ErrorCode.BUSY, () ->
                    refundRepository.claimDue(now, batchSize, properties.retryDelays()));
            if (batch.isEmpty()) {
                return;
            }
            AtomicInteger answered = new AtomicInteger();
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                for (RefundClaim claim : batch) {
                    pool.submit(() -> executeOne(claim, now, answered));
                }
            }
            if (batch.size() < batchSize || answered.get() == 0) {
                return;
            }
        }
    }

    private void executeOne(RefundClaim claim, Instant now, AtomicInteger answered) {
        PspClient.PspRefundResponse response;
        try {
            response = pspClient.createRefund(claim.id(), claim.attemptId(), claim.amountMinor());
            answered.incrementAndGet();
        } catch (PspClient.PspUnavailableException ex) {
            metrics.jobFailed(JOB_NAME);
            handlePspFailure(claim, truncateError(ex), now);
            return;
        }
        try {
            retryingTx.run(ErrorCode.BUSY, () -> {
                orderPaymentApi.lock(claim.orderId());
                if (refundRepository.markSucceeded(claim.id(), response.refundId(), now) != 1) {
                    return null;
                }
                orderPaymentApi.markRefunded(claim.orderId(), claim.attemptId(), now);
                outbox.append(new PaymentRefunded(
                        claim.orderId(), claim.id(), claim.amountMinor(), claim.reason()), now);
                return null;
            });
        } catch (Exception ex) {
            metrics.jobFailed(JOB_NAME);
            log.warn("Refund finalize failed refundId={} reason={}", claim.id(), ex.getClass().getSimpleName());
        }
    }

    private void handlePspFailure(RefundClaim claim, String error, Instant now) {
        try {
            boolean manualReview = RefundRetrySchedule.shouldMarkManualReview(
                    claim.tryCount(), properties.retryDelays());
            boolean marked = retryingTx.run(ErrorCode.BUSY, () -> {
                if (manualReview) {
                    return refundRepository.markManualReview(claim.id(), error, now) == 1;
                }
                refundRepository.recordFailure(claim.id(), error, now);
                return false;
            });
            if (marked) {
                metrics.refundManualReview();
            }
        } catch (Exception ex) {
            log.warn("Refund failure update failed refundId={}", claim.id());
        }
    }

    private static String truncateError(Exception ex) {
        String msg = ex.getMessage();
        String text = (msg == null || msg.isBlank()) ? ex.getClass().getSimpleName() : msg;
        return text.length() > 500 ? text.substring(0, 500) : text;
    }
}
