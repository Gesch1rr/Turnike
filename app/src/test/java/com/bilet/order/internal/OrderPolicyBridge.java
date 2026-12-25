package com.bilet.order.internal;

import java.time.Duration;
import java.time.Instant;

public final class OrderPolicyBridge {

    private OrderPolicyBridge() {}

    public static boolean isRefundWindowOpen(Instant startsAt, Instant now, Duration refundCutoff) {
        return OrderPolicy.isRefundWindowOpen(startsAt, now, refundCutoff);
    }
}
