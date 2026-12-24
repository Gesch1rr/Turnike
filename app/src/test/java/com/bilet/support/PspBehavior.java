package com.bilet.support;

import java.time.Duration;

public final class PspBehavior {

    public enum Kind {
        CAPTURE,
        CAPTURE_WITHOUT_REPLY,
        PENDING,
        DECLINE,
        CAPTURE_AMOUNT,
        HANG,
        FAIL_500
    }

    private final Kind kind;
    private final long amountMinor;
    private final String declineCode;
    private final Duration delay;

    private PspBehavior(Kind kind, long amountMinor, String declineCode, Duration delay) {
        this.kind = kind;
        this.amountMinor = amountMinor;
        this.declineCode = declineCode;
        this.delay = delay;
    }

    public static PspBehavior capture() {
        return new PspBehavior(Kind.CAPTURE, 0, null, Duration.ZERO);
    }

    public static PspBehavior captureWithoutReply() {
        return new PspBehavior(Kind.CAPTURE_WITHOUT_REPLY, 0, null, Duration.ZERO);
    }

    public static PspBehavior pending() {
        return new PspBehavior(Kind.PENDING, 0, null, Duration.ZERO);
    }

    public static PspBehavior decline(String declineCode) {
        return new PspBehavior(Kind.DECLINE, 0, declineCode, Duration.ZERO);
    }

    public static PspBehavior captureAmount(long amountMinor) {
        return new PspBehavior(Kind.CAPTURE_AMOUNT, amountMinor, null, Duration.ZERO);
    }

    public static PspBehavior hang() {
        return new PspBehavior(Kind.HANG, 0, null, Duration.ZERO);
    }

    public static PspBehavior fail500() {
        return new PspBehavior(Kind.FAIL_500, 0, null, Duration.ZERO);
    }

    public PspBehavior withDelay(Duration delay) {
        return new PspBehavior(kind, amountMinor, declineCode, delay);
    }

    public Kind kind() {
        return kind;
    }

    public long amountMinor() {
        return amountMinor;
    }

    public String declineCode() {
        return declineCode;
    }

    public Duration delay() {
        return delay;
    }

    public record PaymentRecord(
            String paymentId,
            String merchantReference,
            String status,
            long amountMinor,
            String declineCode) {}

    public record RefundRecord(String refundId, String merchantReference, long amountMinor, String status) {}
}
