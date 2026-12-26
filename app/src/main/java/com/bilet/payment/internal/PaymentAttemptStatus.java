package com.bilet.payment.internal;

enum PaymentAttemptStatus {
    INITIATED,
    PENDING,
    CAPTURED,
    DECLINED,
    CANCELLED;

    boolean isOpen() {
        return this == INITIATED || this == PENDING;
    }

    boolean isTerminal() {
        return !isOpen();
    }
}
