package com.bilet.inventory.internal;

import com.bilet.inventory.api.HoldStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class InventoryDtos {
    private InventoryDtos() {}

    record SeatPlanRequest(List<SeatItem> seats) {}

    record SeatItem(String section, String row, Integer number, Long priceMinor, Boolean blocked) {}

    record SeatPlanResponse(int seatCount) {}

    record SeatMapResponse(List<SeatMapItem> seats) {}

    record SeatMapItem(long id, String section, String row, int number, long priceMinor, boolean available) {}

    record CreateHoldRequest(List<Long> seatIds) {}

    record HoldResponse(
            UUID holdId,
            UUID eventId,
            HoldStatus status,
            Instant expiresAt,
            long remainingSeconds,
            List<HoldSeatItem> seats
    ) {}

    record HoldSeatItem(long id, String label, long priceMinor) {}
}
