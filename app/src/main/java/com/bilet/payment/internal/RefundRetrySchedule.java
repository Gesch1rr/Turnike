package com.bilet.payment.internal;

import java.time.Duration;
import java.util.List;

final class RefundRetrySchedule {

    private RefundRetrySchedule() {}

    static Duration delayForAttempt(int attemptNumber, List<Duration> delays) {
        if (attemptNumber <= 0 || delays == null || delays.isEmpty()) {
            throw new IllegalArgumentException("Invalid retry attempt schedule");
        }
        int index = Math.min(attemptNumber - 1, delays.size() - 1);
        return delays.get(index);
    }

    static boolean shouldMarkManualReview(int attemptNumber, List<Duration> delays) {
        if (delays == null || delays.isEmpty()) {
            throw new IllegalArgumentException("Retry delays must not be empty");
        }
        return attemptNumber >= delays.size();
    }
}
