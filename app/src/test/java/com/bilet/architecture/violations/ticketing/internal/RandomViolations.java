package com.bilet.architecture.violations.ticketing.internal;

import java.security.SecureRandom;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;

class RandomViolations {

    static class UtilRandomViolation {
        int bad() {
            return new Random().nextInt();
        }
    }

    static class ThreadLocalRandomViolation {
        int bad() {
            return ThreadLocalRandom.current().nextInt();
        }
    }

    static class MathRandomViolation {
        double bad() {
            return Math.random();
        }
    }

    static class AllowedSecureRandom {
        byte[] ok() {
            byte[] buf = new byte[16];
            new SecureRandom().nextBytes(buf);
            return buf;
        }
    }
}
