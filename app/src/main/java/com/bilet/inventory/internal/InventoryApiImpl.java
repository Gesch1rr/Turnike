package com.bilet.inventory.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.SeatConflictException;
import com.bilet.inventory.api.HeldSeat;
import com.bilet.inventory.api.HoldStatus;
import com.bilet.inventory.api.HoldView;
import com.bilet.inventory.api.InventoryApi;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
class InventoryApiImpl implements InventoryApi {

    private final HoldRepository holdRepository;
    private final SeatRepository seatRepository;

    InventoryApiImpl(HoldRepository holdRepository, SeatRepository seatRepository) {
        this.holdRepository = holdRepository;
        this.seatRepository = seatRepository;
    }

    @Override
    public HoldView lockHold(UUID holdId, UUID userId) {
        return holdRepository.lockHoldForUser(holdId, userId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }

    @Override
    public List<HeldSeat> bindToOrder(UUID holdId, Instant now) {
        HoldView hold = holdRepository.lockHoldById(holdId)
                .orElseThrow(() -> new ApiException(ErrorCode.HOLD_EXPIRED));
        if (hold.status() != HoldStatus.ACTIVE || !hold.expiresAt().isAfter(now)) {
            throw new ApiException(ErrorCode.HOLD_EXPIRED);
        }
        List<HeldSeat> seats = seatRepository.clearHoldExpiryOnHeldSeats(holdId);
        if (seats.isEmpty() || seats.size() != hold.seatCount()) {
            throw new ApiException(ErrorCode.HOLD_EXPIRED);
        }
        if (holdRepository.markHoldCheckedOut(holdId, now) != 1) {
            throw new ApiException(ErrorCode.HOLD_EXPIRED);
        }
        return seats;
    }

    @Override
    public void markSold(UUID holdId, Instant now) {
        int expected = holdRepository.markHoldConsumed(holdId, now)
                .orElseThrow(() -> new SeatConflictException("Hold cannot be consumed: " + holdId));
        int updated = seatRepository.markSeatsSold(holdId);
        if (updated != expected) {
            throw new SeatConflictException("Seat count mismatch for hold " + holdId + ": expected " + expected + ", got " + updated);
        }
    }

    @Override
    public void releaseHeld(UUID holdId, HoldStatus end, Instant now) {
        if (end != HoldStatus.RELEASED && end != HoldStatus.EXPIRED) {
            throw new IllegalArgumentException("Invalid release status: " + end);
        }
        holdRepository.closeHoldIfLive(holdId, end, now);
        seatRepository.releaseHeldSeats(holdId);
    }

    @Override
    public void releaseSold(UUID holdId, Instant now) {
        seatRepository.releaseSoldSeats(holdId);
    }
}
