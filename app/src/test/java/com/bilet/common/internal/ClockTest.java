package com.bilet.common.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ClockTest {
    private final ClockConfiguration configuration = new ClockConfiguration();

    @Test
    void GEN_04_mikrosaniyeye_yuvarlanir() {
        Clock clock = configuration.clock(new ClockProperties(Duration.ZERO));
        assertThat(clock.getZone()).isEqualTo(ZoneOffset.UTC);

        for (int i = 0; i < 1_000; i++) {
            Instant instant = clock.instant();
            assertThat(instant.getNano() % 1_000).isZero();
        }
    }

    @Test
    void GEN_04_offset_ile_saat_kayar() {
        Clock base = configuration.clock(new ClockProperties(Duration.ZERO));
        Duration shift = Duration.ofMinutes(15).plusNanos(555);
        Clock shifted = configuration.clock(new ClockProperties(shift));
        Clock negative = configuration.clock(new ClockProperties(Duration.ofSeconds(-30)));

        Instant before = base.instant();
        Instant moved = shifted.instant();
        Instant back = negative.instant();
        Instant after = base.instant();

        assertThat(moved.getNano() % 1_000).isZero();
        assertThat(back.getNano() % 1_000).isZero();
        assertThat(moved).isBetween(before.plus(Duration.ofMinutes(15)).minusSeconds(1),
                after.plus(Duration.ofMinutes(15)).plusSeconds(1));
        assertThat(back).isBetween(before.minusSeconds(31), after.minusSeconds(29));

        Clock istanbul = shifted.withZone(ZoneId.of("Europe/Istanbul"));
        assertThat(istanbul.getZone()).isEqualTo(ZoneId.of("Europe/Istanbul"));
        assertThat(istanbul.instant().getNano() % 1_000).isZero();
    }
}
