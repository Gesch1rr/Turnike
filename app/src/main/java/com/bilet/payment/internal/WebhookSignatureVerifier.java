package com.bilet.payment.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
class WebhookSignatureVerifier {

    private final byte[] secretBytes;
    private final long toleranceSeconds;
    private final Clock clock;

    WebhookSignatureVerifier(PaymentProperties properties, Clock clock) {
        this.secretBytes = properties.webhookSecret().getBytes(StandardCharsets.UTF_8);
        this.toleranceSeconds = properties.webhookTimestampTolerance().toSeconds();
        this.clock = clock;
    }

    void verify(String signatureHeader, byte[] rawBody) {
        if (signatureHeader == null || signatureHeader.isBlank() || rawBody == null) {
            throw new ApiException(ErrorCode.BAD_SIGNATURE);
        }
        String timestampPart = null;
        String v1Part = null;
        for (String part : signatureHeader.split(",")) {
            String trimmed = part.trim();
            if (trimmed.startsWith("t=")) {
                timestampPart = trimmed.substring(2);
            } else if (trimmed.startsWith("v1=")) {
                v1Part = trimmed.substring(3);
            }
        }
        if (timestampPart == null || v1Part == null || v1Part.length() != 64) {
            throw new ApiException(ErrorCode.BAD_SIGNATURE);
        }
        long timestampSeconds;
        try {
            timestampSeconds = Long.parseLong(timestampPart);
        } catch (NumberFormatException e) {
            throw new ApiException(ErrorCode.BAD_SIGNATURE);
        }
        long nowSeconds = clock.instant().getEpochSecond();
        if (Math.abs(nowSeconds - timestampSeconds) > toleranceSeconds) {
            throw new ApiException(ErrorCode.BAD_SIGNATURE);
        }
        byte[] provided;
        try {
            provided = HexFormat.of().parseHex(v1Part);
        } catch (IllegalArgumentException e) {
            throw new ApiException(ErrorCode.BAD_SIGNATURE);
        }
        byte[] expected = computeHmac(timestampPart, rawBody);
        if (!MessageDigest.isEqual(expected, provided)) {
            throw new ApiException(ErrorCode.BAD_SIGNATURE);
        }
    }

    private byte[] computeHmac(String timestampPart, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secretBytes, "HmacSHA256"));
            mac.update((timestampPart + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(rawBody);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to verify webhook signature", e);
        }
    }
}
