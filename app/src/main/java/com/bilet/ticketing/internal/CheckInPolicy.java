package com.bilet.ticketing.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import java.time.Duration;
import java.time.Instant;

final class CheckInPolicy {

    private CheckInPolicy() {}

    static boolean isOpen(Instant startsAt, Instant now, Duration openBefore) {
        return !now.isBefore(startsAt.minus(openBefore));
    }

    static void requireOpen(Instant startsAt, Instant now, Duration openBefore) {
        if (!isOpen(startsAt, now, openBefore)) {
            throw new ApiException(ErrorCode.CHECKIN_NOT_OPEN);
        }
    }
}
