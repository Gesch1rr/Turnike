package com.bilet.order.api;

public sealed interface ConfirmResult {
    record Confirmed() implements ConfirmResult {}
    record Rejected(RefundReason reason) implements ConfirmResult {}
}
