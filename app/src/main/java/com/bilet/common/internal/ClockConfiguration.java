package com.bilet.common.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ClockConfiguration {

    @Bean
    Clock clock(ClockProperties properties) {
        return new MicrosecondClock(ZoneOffset.UTC, properties.offset());
    }

    private static Instant currentInstant() {
        return Instant.now();
    }

    private static final class MicrosecondClock extends Clock {
        private final ZoneId zone;
        private final Duration offset;

        private MicrosecondClock(ZoneId zone, Duration offset) {
            this.zone = zone;
            this.offset = offset;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this.zone.equals(zone) ? this : new MicrosecondClock(zone, offset);
        }

        @Override
        public Instant instant() {
            return currentInstant().plus(offset).truncatedTo(ChronoUnit.MICROS);
        }
    }
}
