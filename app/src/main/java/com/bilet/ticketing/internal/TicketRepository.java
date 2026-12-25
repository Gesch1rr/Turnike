package com.bilet.ticketing.internal;

import com.bilet.ticketing.api.TicketLine;
import com.bilet.ticketing.api.TicketStatus;
import com.bilet.ticketing.api.TicketView;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class TicketRepository {

    private final JdbcClient jdbc;

    TicketRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    boolean insertIfCodeUnique(UUID orderId, UUID eventId, TicketLine line, String code, Instant now) {
        int inserted = jdbc.sql("""
                INSERT INTO ticket (id, order_id, order_item_id, event_id, event_seat_id, seat_label, code, status, issued_at)
                VALUES (:id, :orderId, :orderItemId, :eventId, :seatId, :seatLabel, :code, 'VALID', :now)
                ON CONFLICT (code) DO NOTHING
                """)
                .param("id", UUID.randomUUID())
                .param("orderId", orderId)
                .param("orderItemId", line.orderItemId())
                .param("eventId", eventId)
                .param("seatId", line.seatId())
                .param("seatLabel", line.seatLabel())
                .param("code", code)
                .param("now", ts(now))
                .update();
        return inserted == 1;
    }

    List<LockedTicket> lockByOrder(UUID orderId) {
        return jdbc.sql("""
                SELECT id, status, used_at
                FROM ticket
                WHERE order_id = :orderId
                ORDER BY id ASC
                FOR NO KEY UPDATE
                """)
                .param("orderId", orderId)
                .query((rs, rn) -> new LockedTicket(
                        rs.getObject("id", UUID.class),
                        TicketStatus.valueOf(rs.getString("status")),
                        toInstant(rs.getTimestamp("used_at"))))
                .list();
    }

    int voidValidByOrder(UUID orderId, Instant now) {
        return jdbc.sql("""
                UPDATE ticket
                SET status = 'VOID', voided_at = :now
                WHERE order_id = :orderId AND status = 'VALID'
                """)
                .param("now", ts(now))
                .param("orderId", orderId)
                .update();
    }

    int voidLiveByOrder(UUID orderId, Instant now) {
        return jdbc.sql("""
                UPDATE ticket
                SET status = 'VOID', voided_at = :now
                WHERE order_id = :orderId AND status IN ('VALID', 'USED')
                """)
                .param("now", ts(now))
                .param("orderId", orderId)
                .update();
    }

    List<TicketView> findByOrder(UUID orderId) {
        return jdbc.sql("""
                SELECT code, seat_label, status, used_at
                FROM ticket
                WHERE order_id = :orderId
                ORDER BY order_item_id ASC
                """)
                .param("orderId", orderId)
                .query(TicketRepository::mapView)
                .list();
    }

    Optional<CheckInHit> markUsedIfValid(UUID eventId, String code, Instant now) {
        return jdbc.sql("""
                UPDATE ticket
                SET status = 'USED', used_at = :now
                WHERE code = :code AND event_id = :eventId AND status = 'VALID'
                RETURNING seat_label, used_at
                """)
                .param("now", ts(now))
                .param("code", code)
                .param("eventId", eventId)
                .query((rs, rn) -> new CheckInHit(
                        rs.getString("seat_label"),
                        toInstant(rs.getTimestamp("used_at"))))
                .optional();
    }

    Optional<TicketLookup> findByCode(String code) {
        return jdbc.sql("""
                SELECT event_id, status, used_at
                FROM ticket
                WHERE code = :code
                """)
                .param("code", code)
                .query((rs, rn) -> new TicketLookup(
                        rs.getObject("event_id", UUID.class),
                        TicketStatus.valueOf(rs.getString("status")),
                        toInstant(rs.getTimestamp("used_at"))))
                .optional();
    }

    private static TicketView mapView(ResultSet rs, int rowNum) throws SQLException {
        return new TicketView(
                rs.getString("code"),
                rs.getString("seat_label"),
                TicketStatus.valueOf(rs.getString("status")),
                toInstant(rs.getTimestamp("used_at")));
    }

    private static Instant toInstant(Timestamp ts) {
        return ts != null ? ts.toInstant() : null;
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    record LockedTicket(UUID id, TicketStatus status, Instant usedAt) {}

    record CheckInHit(String seatLabel, Instant usedAt) {}

    record TicketLookup(UUID eventId, TicketStatus status, Instant usedAt) {}
}
