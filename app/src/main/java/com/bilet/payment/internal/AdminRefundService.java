package com.bilet.payment.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class AdminRefundService {

    private final RefundRepository refundRepository;
    private final RetryingTransaction retryingTx;
    private final Clock clock;

    AdminRefundService(RefundRepository refundRepository, RetryingTransaction retryingTx, Clock clock) {
        this.refundRepository = refundRepository;
        this.retryingTx = retryingTx;
        this.clock = clock;
    }

    AdminRefundListResponse listRefunds(RefundStatus status) {
        return new AdminRefundListResponse(refundRepository.listByStatus(status));
    }

    RetryRefundResponse retryRefund(UUID refundId) {
        Instant now = clock.instant();
        retryingTx.run(ErrorCode.BUSY, () -> {
            RefundRow refund = refundRepository.lockById(refundId)
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
            if (refund.status() != RefundStatus.MANUAL_REVIEW) {
                throw new ApiException(ErrorCode.REFUND_NOT_RETRYABLE);
            }
            if (refundRepository.resetForRetry(refundId, now) != 1) {
                throw new ApiException(ErrorCode.REFUND_NOT_RETRYABLE);
            }
            return null;
        });
        return new RetryRefundResponse(refundId, RefundStatus.REQUESTED.name());
    }
}
