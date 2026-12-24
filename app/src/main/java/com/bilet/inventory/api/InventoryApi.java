package com.bilet.inventory.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface InventoryApi {
    HoldView lockHold(UUID holdId, UUID userId);
    List<HeldSeat> bindToOrder(UUID holdId, Instant now);
    void markSold(UUID holdId, Instant now);
    void releaseHeld(UUID holdId, HoldStatus end, Instant now);
    void releaseSold(UUID holdId, Instant now);
}
