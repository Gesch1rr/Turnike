package com.bilet.inventory;

import com.bilet.inventory.api.HeldSeat;
import com.bilet.inventory.api.InventoryApi;
import com.bilet.support.IntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

@TestPropertySource(properties = "server.tomcat.accept-count=1000")
public abstract class InventoryIntegrationTest extends IntegrationTest {

    @Autowired
    protected InventoryApi inventoryApi;

    @Autowired
    protected TransactionTemplate tx;

    protected static int raceScale() {
        return Math.max(1, Integer.getInteger("yaris.kat", 1));
    }

    protected static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    protected static Map<String, Object> holdBody(List<Long> seatIds) {
        return Map.of("seatIds", seatIds);
    }

    protected String seatStatus(long seatId) {
        return jdbc.sql("SELECT status FROM event_seat WHERE id = :id")
                .param("id", seatId)
                .query(String.class)
                .single();
    }

    protected UUID seatHoldId(long seatId) {
        return jdbc.sql("SELECT hold_id FROM event_seat WHERE id = :id")
                .param("id", seatId)
                .query(UUID.class)
                .single();
    }

    protected String holdStatus(UUID holdId) {
        return jdbc.sql("SELECT status FROM seat_hold WHERE id = :id")
                .param("id", holdId)
                .query(String.class)
                .single();
    }

    protected int holdCount() {
        return jdbc.sql("SELECT count(*) FROM seat_hold").query(Integer.class).single();
    }

    protected void resetEventSeats(UUID eventId) {
        jdbc.sql("""
                UPDATE event_seat
                SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL, hold_expires_at = NULL
                WHERE event_id = :eventId AND status <> 'BLOCKED'
                """)
                .param("eventId", eventId)
                .update();
        jdbc.sql("DELETE FROM seat_hold WHERE event_id = :eventId")
                .param("eventId", eventId)
                .update();
        clock.advance(Duration.ZERO);
    }

    protected UUID checkoutViaInventoryApi(UUID holdId, UUID userId, Instant now) {
        return tx.execute(status -> {
            var hold = inventoryApi.lockHold(holdId, userId);
            List<HeldSeat> seats = inventoryApi.bindToOrder(holdId, now);
            long total = seats.stream().mapToLong(HeldSeat::priceMinor).reduce(0L, Math::addExact);
            Instant deadline = hold.expiresAt().isAfter(now.plus(Duration.ofMinutes(5)))
                    ? hold.expiresAt()
                    : now.plus(Duration.ofMinutes(5));
            UUID orderId = UUID.randomUUID();
            jdbc.sql("""
                    INSERT INTO orders (id, user_id, event_id, hold_id, status, total_minor, currency,
                        payment_deadline, created_at, updated_at)
                    VALUES (:id, :userId, :eventId, :holdId, 'PENDING_PAYMENT', :total, 'TRY', :deadline, :now, :now)
                    """)
                    .param("id", orderId)
                    .param("userId", userId)
                    .param("eventId", hold.eventId())
                    .param("holdId", holdId)
                    .param("total", total)
                    .param("deadline", ts(deadline))
                    .param("now", ts(now))
                    .update();
            for (HeldSeat seat : seats) {
                jdbc.sql("""
                        INSERT INTO order_item (order_id, event_seat_id, seat_label, price_minor)
                        VALUES (:orderId, :seatId, :label, :price)
                        """)
                        .param("orderId", orderId)
                        .param("seatId", seat.seatId())
                        .param("label", seat.label())
                        .param("price", seat.priceMinor())
                        .update();
            }
            return orderId;
        });
    }
}
