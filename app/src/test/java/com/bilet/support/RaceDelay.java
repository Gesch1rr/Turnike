package com.bilet.support;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.LockSupport;
import java.util.random.RandomGenerator;

public record RaceDelay(long firstNanos, long secondNanos) {

    public static RaceDelay alternating(int tour, Duration max) {
        return alternating(tour, max, ThreadLocalRandom.current());
    }

    public static RaceDelay alternating(int tour, Duration max, RandomGenerator random) {
        long nanos = random.nextLong(max.toNanos());
        return tour % 2 == 0 ? new RaceDelay(nanos, 0) : new RaceDelay(0, nanos);
    }

    public void beforeFirst() {
        LockSupport.parkNanos(firstNanos);
    }

    public void beforeSecond() {
        LockSupport.parkNanos(secondNanos);
    }
}
