package com.bilet.payment;

import com.bilet.support.RaceDelay;
import java.time.Duration;
import java.util.Random;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

record RaceDelays(long seed, Random random) {

    private static final Logger log = LoggerFactory.getLogger(RaceDelays.class);
    private static final Duration MAX_DELAY = Duration.ofMillis(25);

    static RaceDelays seeded(String scenario) {
        long seed = System.nanoTime();
        log.info("{} seed={}", scenario, seed);
        return new RaceDelays(seed, new Random(seed));
    }

    RaceDelay next(int tour) {
        return RaceDelay.alternating(tour, MAX_DELAY, random);
    }
}
