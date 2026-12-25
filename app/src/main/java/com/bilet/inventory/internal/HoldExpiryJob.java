package com.bilet.inventory.internal;

import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class HoldExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(HoldExpiryJob.class);
    private static final int PAGE_SIZE = 100;

    private final HoldRepository holdRepository;
    private final SeatRepository seatRepository;
    private final RetryingTransaction retryingTransaction;
    private final Clock clock;
    private final Counter jobFailed;

    HoldExpiryJob(
            HoldRepository holdRepository,
            SeatRepository seatRepository,
            RetryingTransaction retryingTransaction,
            Clock clock,
            MeterRegistry meterRegistry
    ) {
        this.holdRepository = holdRepository;
        this.seatRepository = seatRepository;
        this.retryingTransaction = retryingTransaction;
        this.clock = clock;
        this.jobFailed = meterRegistry.counter("job.failed", "job", "HoldExpiryJob");
    }

    @Scheduled(fixedDelayString = "${app.jobs.hold-expiry.interval}")
    void scheduled() {
        runOnce(clock.instant());
    }

    void runOnce(Instant now) {
        UUID after = null;
        while (true) {
            List<UUID> ids = holdRepository.findExpiredActiveHoldPage(now, after, PAGE_SIZE);
            if (ids.isEmpty()) {
                return;
            }
            for (UUID holdId : ids) {
                after = holdId;
                try {
                    retryingTransaction.run(ErrorCode.BUSY, () -> {
                        if (holdRepository.expireHoldIfDue(holdId, now) > 0) {
                            seatRepository.releaseHeldSeats(holdId);
                        }
                        return null;
                    });
                } catch (RuntimeException ex) {
                    jobFailed.increment();
                    log.warn("HoldExpiryJob failed for hold {}: {}", holdId, ex.getClass().getSimpleName());
                }
            }
            if (ids.size() < PAGE_SIZE) {
                return;
            }
        }
    }
}
