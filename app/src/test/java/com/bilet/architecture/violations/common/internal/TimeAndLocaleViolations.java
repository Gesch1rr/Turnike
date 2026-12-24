package com.bilet.architecture.violations.common.internal;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import org.springframework.context.annotation.Bean;

class TimeAndLocaleViolations {

    static class LocalDateTimeViolation {
        LocalDateTime bad() {
            return LocalDateTime.MIN;
        }
    }

    static class InstantNowViolation {
        Instant bad() {
            return Instant.now();
        }
    }

    static class AllowedClockBeanFactory {
        @Bean
        Clock appClock() {
            Instant.now();
            return Clock.systemUTC();
        }
    }

    static class LowerCaseViolation {
        String bad(String s) {
            return s.toLowerCase();
        }
    }

    static class UpperCaseViolation {
        String bad(String s) {
            return s.toUpperCase();
        }
    }
}
