package com.bilet.payment.internal;

import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
import com.bilet.order.api.OrderPaymentApi;
import com.bilet.order.api.OverdueOrder;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class PaymentDeadlineJob {

    private static final Logger log = LoggerFactory.getLogger(PaymentDeadlineJob.class);
    private static final String JOB_NAME = "PaymentDeadlineJob";
    private static final int PAGE_SIZE = 100;

    private final PaymentProperties properties;
    private final RetryingTransaction retryingTx;
    private final OrderPaymentApi orderPaymentApi;
    private final PaymentAttemptRepository attemptRepository;
    private final PspClient pspClient;
    private final PaymentResultApplier resultApplier;
    private final PaymentMetrics metrics;
    private final Clock clock;

    PaymentDeadlineJob(
            PaymentProperties properties,
            RetryingTransaction retryingTx,
            OrderPaymentApi orderPaymentApi,
            PaymentAttemptRepository attemptRepository,
            PspClient pspClient,
            PaymentResultApplier resultApplier,
            PaymentMetrics metrics,
            Clock clock) {
        this.properties = properties;
        this.retryingTx = retryingTx;
        this.orderPaymentApi = orderPaymentApi;
        this.attemptRepository = attemptRepository;
        this.pspClient = pspClient;
        this.resultApplier = resultApplier;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.jobs.payment-deadline.interval}")
    void scheduled() {
        runOnce(clock.instant());
    }

    void runOnce(Instant now) {
        List<OverdueOrder> waitingForPsp = closeOrdersWithoutOpenAttempt(now);
        waitingForPsp.sort(Comparator.comparing(OverdueOrder::paymentDeadline).thenComparing(OverdueOrder::id));
        int batchSize = properties.pspBatchSize();
        boolean pspDown = false;
        for (int start = 0; start < waitingForPsp.size(); start += batchSize) {
            List<OverdueOrder> group = waitingForPsp.subList(start, Math.min(start + batchSize, waitingForPsp.size()));
            if (pspDown) {
                expireWithoutPsp(group, now);
            } else {
                pspDown = !cancelGroupAtPsp(group, now);
            }
        }
    }

    private List<OverdueOrder> closeOrdersWithoutOpenAttempt(Instant now) {
        List<OverdueOrder> waitingForPsp = new ArrayList<>();
        UUID after = null;
        List<OverdueOrder> page;
        do {
            page = orderPaymentApi.findOverdue(now, after, PAGE_SIZE);
            for (OverdueOrder order : page) {
                after = order.id();
                if (needsPspAnswer(order, now)) {
                    waitingForPsp.add(order);
                }
            }
        } while (page.size() == PAGE_SIZE);
        return waitingForPsp;
    }

    private boolean needsPspAnswer(OverdueOrder order, Instant now) {
        try {
            boolean closed = tryCloseWithoutOpenAttempt(order.id(), now);
            return !closed && !now.isBefore(order.paymentDeadline().plus(properties.deadlineGrace()));
        } catch (Exception ex) {
            metrics.jobFailed(JOB_NAME);
            log.warn("Deadline fast-close failed orderId={} reason={}", order.id(), ex.getClass().getSimpleName());
            return false;
        }
    }

    private void expireWithoutPsp(List<OverdueOrder> group, Instant now) {
        for (OverdueOrder order : group) {
            if (isHardExpired(order, now)) {
                forceExpireQuietly(order.id(), now);
            }
        }
    }

    private boolean cancelGroupAtPsp(List<OverdueOrder> group, Instant now) {
        AtomicInteger attempted = new AtomicInteger();
        AtomicInteger answered = new AtomicInteger();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (OverdueOrder order : group) {
                pool.submit(() -> cancelAndFinalize(order, now, attempted, answered));
            }
        }
        return attempted.get() == 0 || answered.get() > 0;
    }

    private boolean tryCloseWithoutOpenAttempt(UUID orderId, Instant now) {
        return retryingTx.run(ErrorCode.BUSY, () -> {
            orderPaymentApi.lock(orderId);
            if (attemptRepository.findOpenAttemptId(orderId).isPresent()) {
                return false;
            }
            orderPaymentApi.expire(orderId, now);
            return true;
        });
    }

    private void cancelAndFinalize(
            OverdueOrder order,
            Instant now,
            AtomicInteger attempted,
            AtomicInteger answered) {
        try {
            boolean hard = isHardExpired(order, now);
            Optional<UUID> openAttemptOpt = attemptRepository.findOpenAttemptId(order.id());
            if (openAttemptOpt.isPresent()) {
                UUID attemptId = openAttemptOpt.get();
                attempted.incrementAndGet();
                try {
                    PspClient.PspPaymentResponse resp = pspClient.cancelPayment(attemptId);
                    answered.incrementAndGet();
                    resultApplier.applyResult(PspPaymentResult.from(attemptId, resp), now);
                } catch (PspClient.PspUnavailableException ex) {
                    metrics.jobFailed(JOB_NAME);
                    log.warn("Deadline PSP cancel unavailable orderId={} attemptId={} reason={}",
                            order.id(), attemptId, ex.getMessage());
                }
            }
            retryingTx.run(ErrorCode.BUSY, () -> {
                orderPaymentApi.lock(order.id());
                if (hard || attemptRepository.findOpenAttemptId(order.id()).isEmpty()) {
                    orderPaymentApi.expire(order.id(), now);
                }
                return null;
            });
        } catch (Exception ex) {
            metrics.jobFailed(JOB_NAME);
            log.warn("Deadline finalize failed orderId={} reason={}", order.id(), ex.getClass().getSimpleName());
        }
    }

    private void forceExpireQuietly(UUID orderId, Instant now) {
        try {
            retryingTx.run(ErrorCode.BUSY, () -> {
                orderPaymentApi.lock(orderId);
                orderPaymentApi.expire(orderId, now);
                return null;
            });
        } catch (Exception ex) {
            metrics.jobFailed(JOB_NAME);
            log.warn("Deadline force-expire failed orderId={} reason={}", orderId, ex.getClass().getSimpleName());
        }
    }

    private boolean isHardExpired(OverdueOrder order, Instant now) {
        return !now.isBefore(order.paymentDeadline().plus(properties.deadlineMaxWait()));
    }
}
