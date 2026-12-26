package com.bilet.payment.internal;

final class PaymentStatusTransition {

    private PaymentStatusTransition() {}

    static boolean shouldApply(PaymentAttemptStatus current, PaymentAttemptStatus incoming) {
        if (incoming == PaymentAttemptStatus.INITIATED) {
            return false;
        }
        if (current == PaymentAttemptStatus.CAPTURED) {
            return false;
        }
        if (incoming == PaymentAttemptStatus.CAPTURED) {
            return true;
        }
        if (current == PaymentAttemptStatus.DECLINED || current == PaymentAttemptStatus.CANCELLED) {
            return false;
        }
        return current != incoming;
    }
}
