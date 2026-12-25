package com.bilet.order.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.inventory.api.HeldSeat;
import com.bilet.order.api.OrderStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

final class OrderPolicy {

    private OrderPolicy() {}

    static Instant computePaymentDeadline(Instant holdExpiresAt, Instant now, Duration minPaymentWindow) {
        Instant minimum = now.plus(minPaymentWindow);
        return holdExpiresAt.isAfter(minimum) ? holdExpiresAt : minimum;
    }

    static long computeTotalMinor(List<HeldSeat> seats) {
        long total = 0L;
        for (HeldSeat seat : seats) {
            total = Math.addExact(total, seat.priceMinor());
        }
        return total;
    }

    static boolean isRefundWindowOpen(Instant startsAt, Instant now, Duration refundCutoff) {
        return now.isBefore(startsAt.minus(refundCutoff));
    }

    static void requireRefundWindowOpen(Instant startsAt, Instant now, Duration refundCutoff) {
        if (!isRefundWindowOpen(startsAt, now, refundCutoff)) {
            throw new ApiException(ErrorCode.REFUND_WINDOW_CLOSED);
        }
    }

    static long remainingSeconds(Instant deadline, Instant now, OrderStatus status) {
        if (status != OrderStatus.PENDING_PAYMENT) {
            return 0L;
        }
        return Math.max(0L, Duration.between(now, deadline).toSeconds());
    }
}
