package com.bilet.architecture.violations.payment.internal;

import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Mac;

class WebhookSignatureViolations {

    static class NonConstantTimeVerifier {
        boolean verify(Mac mac, byte[] payload, byte[] expected) {
            return Arrays.equals(mac.doFinal(payload), expected);
        }
    }

    static class ConstantTimeVerifier {
        boolean verify(Mac mac, byte[] payload, byte[] expected) {
            return MessageDigest.isEqual(mac.doFinal(payload), expected);
        }
    }
}
