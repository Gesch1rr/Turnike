package com.bilet.support;

import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

public final class MutableClock extends Clock {

    private final AtomicReference<Instant> current;
    private final ThreadLocal<Duration> drift = ThreadLocal.withInitial(() -> Duration.ZERO);
    private final Runnable onShift;
    private final ZoneId zone;

    public MutableClock(Instant initial, Runnable onShift) {
        this(initial, ZoneOffset.UTC, onShift);
    }

    private MutableClock(Instant initial, ZoneId zone, Runnable onShift) {
        this.current = new AtomicReference<>(initial.truncatedTo(ChronoUnit.MICROS));
        this.zone = Objects.requireNonNull(zone);
        this.onShift = onShift != null ? onShift : () -> {};
    }

    public void reset(Instant instant) {
        current.set(instant.truncatedTo(ChronoUnit.MICROS));
        drift.remove();
    }

    public void set(Instant instant) {
        current.set(instant.truncatedTo(ChronoUnit.MICROS));
        onShift.run();
    }

    public void advance(Duration duration) {
        current.updateAndGet(t -> t.plus(duration).truncatedTo(ChronoUnit.MICROS));
        onShift.run();
    }

    public void advanceKeepingRedis(Duration duration) {
        current.updateAndGet(t -> t.plus(duration).truncatedTo(ChronoUnit.MICROS));
    }

    public <T> T withDrift(Duration offset, Callable<T> action) throws Exception {
        Duration previous = drift.get();
        drift.set(previous.plus(offset));
        try {
            return action.call();
        } finally {
            if (previous.isZero()) {
                drift.remove();
            } else {
                drift.set(previous);
            }
        }
    }

    public void withDrift(Duration offset, Runnable action) {
        Duration previous = drift.get();
        drift.set(previous.plus(offset));
        try {
            action.run();
        } finally {
            if (previous.isZero()) {
                drift.remove();
            } else {
                drift.set(previous);
            }
        }
    }

    public Ticker ticker() {
        return () -> {
            Instant now = instant();
            return now.getEpochSecond() * 1_000_000_000L + now.getNano();
        };
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId newZone) {
        if (zone.equals(newZone)) {
            return this;
        }
        return new Clock() {
            @Override
            public ZoneId getZone() {
                return newZone;
            }

            @Override
            public Clock withZone(ZoneId other) {
                return MutableClock.this.withZone(other);
            }

            @Override
            public Instant instant() {
                return MutableClock.this.instant();
            }
        };
    }

    @Override
    public Instant instant() {
        Duration offset = drift.get();
        Instant base = current.get();
        return offset.isZero() ? base : base.plus(offset).truncatedTo(ChronoUnit.MICROS);
    }
}
