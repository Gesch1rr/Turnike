package com.bilet.inventory.internal;

import com.bilet.catalog.api.PublishGuard;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class InventoryPublishGuard implements PublishGuard {

    private final SeatPlanRepository seatPlanRepository;

    InventoryPublishGuard(SeatPlanRepository seatPlanRepository) {
        this.seatPlanRepository = seatPlanRepository;
    }

    @Override
    public void check(UUID eventId) {
        if (!seatPlanRepository.hasAnySeat(eventId)) {
            throw new ApiException(ErrorCode.EVENT_HAS_NO_SEATS);
        }
    }
}
