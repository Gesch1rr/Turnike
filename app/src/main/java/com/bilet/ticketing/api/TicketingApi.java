package com.bilet.ticketing.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface TicketingApi {
    void issue(UUID orderId, UUID eventId, List<TicketLine> lines, Instant now);
    void voidForUser(UUID orderId, Instant now);
    void voidForEvent(UUID orderId, Instant now);
    List<TicketView> findByOrder(UUID orderId);
}
