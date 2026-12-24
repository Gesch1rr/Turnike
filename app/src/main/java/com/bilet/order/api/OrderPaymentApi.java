package com.bilet.order.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OrderPaymentApi {
    OrderView lock(UUID orderId);
    void requirePayable(UUID orderId, Instant now);
    ConfirmResult confirm(UUID orderId, UUID attemptId, long capturedMinor, Instant now);
    void closeForSeatConflict(UUID orderId, Instant now);
    boolean expire(UUID orderId, Instant now);
    void markRefunded(UUID orderId, UUID attemptId, Instant now);
    List<OverdueOrder> findOverdue(Instant now, UUID after, int limit);
    List<RefundCandidate> findRefundPending(Instant olderThan, UUID after, int limit);
}
