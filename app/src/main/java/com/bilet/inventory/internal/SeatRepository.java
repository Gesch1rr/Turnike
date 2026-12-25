package com.bilet.inventory.internal;

import com.bilet.inventory.api.HeldSeat;
import com.bilet.inventory.internal.InventoryDtos.SeatMapItem;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.SqlTypeValue;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class SeatRepository {

    private static final String CLAIM_SEATS_SQL = """
            WITH picked AS (
                SELECT id FROM event_seat
                WHERE event_id = :eventId AND id = ANY(:seatIds)
                  AND (status = 'AVAILABLE' OR (status = 'HELD' AND hold_expires_at <= :now))
                ORDER BY id
                FOR NO KEY UPDATE NOWAIT
            )
            UPDATE event_seat s
            SET status = 'HELD', hold_id = :holdId, owner_user_id = :userId, hold_expires_at = :expiresAt
            FROM picked
            WHERE s.id = picked.id
            RETURNING s.id, s.section, s.row_label, s.seat_number, s.price_minor
            """;

    private final JdbcClient jdbc;

    SeatRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<SeatMapItem> findSeatMap(UUID eventId, Instant now) {
        return jdbc.sql("""
                SELECT id, section, row_label, seat_number, price_minor,
                       (status = 'AVAILABLE' OR (status = 'HELD' AND hold_expires_at IS NOT NULL AND hold_expires_at <= :now)) AS available
                FROM event_seat
                WHERE event_id = :eventId
                ORDER BY section, row_label, seat_number, id
                """)
                .param("eventId", eventId)
                .param("now", ts(now))
                .query((rs, rn) -> new SeatMapItem(
                        rs.getLong("id"),
                        rs.getString("section"),
                        rs.getString("row_label"),
                        rs.getInt("seat_number"),
                        rs.getLong("price_minor"),
                        rs.getBoolean("available")))
                .list();
    }

    int countSoldSeats(UUID eventId, UUID userId) {
        Integer count = jdbc.sql("""
                SELECT count(*) FROM event_seat
                WHERE event_id = :eventId AND owner_user_id = :userId AND status = 'SOLD'
                """)
                .param("eventId", eventId)
                .param("userId", userId)
                .query(Integer.class)
                .single();
        return count != null ? count : 0;
    }

    List<HeldSeat> claimSeats(UUID eventId, List<Long> seatIds, UUID holdId, UUID userId, Instant expiresAt, Instant now) {
        List<HeldSeat> claimed = jdbc.sql(CLAIM_SEATS_SQL)
                .param("eventId", eventId)
                .param("seatIds", bigintArray(seatIds))
                .param("now", ts(now))
                .param("holdId", holdId)
                .param("userId", userId)
                .param("expiresAt", ts(expiresAt))
                .query(SeatRepository::mapHeldSeat)
                .list();
        return claimed.stream().sorted(Comparator.comparingLong(HeldSeat::seatId)).toList();
    }

    List<Long> findExistingSeatIds(UUID eventId, List<Long> seatIds) {
        return jdbc.sql("""
                SELECT id FROM event_seat
                WHERE event_id = :eventId AND id = ANY(:seatIds)
                ORDER BY id
                """)
                .param("eventId", eventId)
                .param("seatIds", bigintArray(seatIds))
                .query(Long.class)
                .list();
    }

    List<HeldSeat> findSeatsByHold(UUID holdId) {
        return jdbc.sql("""
                SELECT id, section, row_label, seat_number, price_minor
                FROM event_seat
                WHERE hold_id = :holdId
                ORDER BY id
                """)
                .param("holdId", holdId)
                .query(SeatRepository::mapHeldSeat)
                .list();
    }

    List<HeldSeat> findHeldSeatsByHold(UUID holdId) {
        return jdbc.sql("""
                SELECT id, section, row_label, seat_number, price_minor
                FROM event_seat
                WHERE hold_id = :holdId AND status = 'HELD'
                ORDER BY id
                """)
                .param("holdId", holdId)
                .query(SeatRepository::mapHeldSeat)
                .list();
    }

    List<Long> releaseHeldSeatsReturningIds(UUID holdId) {
        return jdbc.sql("""
                UPDATE event_seat
                SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL, hold_expires_at = NULL
                WHERE hold_id = :holdId AND status = 'HELD'
                RETURNING id
                """)
                .param("holdId", holdId)
                .query(Long.class)
                .list();
    }

    int releaseHeldSeats(UUID holdId) {
        return jdbc.sql("""
                UPDATE event_seat
                SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL, hold_expires_at = NULL
                WHERE hold_id = :holdId AND status = 'HELD'
                """)
                .param("holdId", holdId)
                .update();
    }

    List<HeldSeat> clearHoldExpiryOnHeldSeats(UUID holdId) {
        List<HeldSeat> bound = jdbc.sql("""
                UPDATE event_seat
                SET hold_expires_at = NULL
                WHERE hold_id = :holdId AND status = 'HELD'
                RETURNING id, section, row_label, seat_number, price_minor
                """)
                .param("holdId", holdId)
                .query(SeatRepository::mapHeldSeat)
                .list();
        return bound.stream().sorted(Comparator.comparingLong(HeldSeat::seatId)).toList();
    }

    int markSeatsSold(UUID holdId) {
        return jdbc.sql("""
                UPDATE event_seat
                SET status = 'SOLD', hold_expires_at = NULL
                WHERE hold_id = :holdId AND status = 'HELD'
                """)
                .param("holdId", holdId)
                .update();
    }

    int releaseSoldSeats(UUID holdId) {
        return jdbc.sql("""
                UPDATE event_seat
                SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL, hold_expires_at = NULL
                WHERE hold_id = :holdId AND status = 'SOLD'
                """)
                .param("holdId", holdId)
                .update();
    }

    private static HeldSeat mapHeldSeat(ResultSet rs, int rowNum) throws SQLException {
        String label = rs.getString("section") + " / " + rs.getString("row_label") + " / " + rs.getInt("seat_number");
        return new HeldSeat(rs.getLong("id"), label, rs.getLong("price_minor"));
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static SqlTypeValue bigintArray(List<Long> ids) {
        Long[] values = ids.toArray(Long[]::new);
        return (ps, paramIndex, sqlType, typeName) -> {
            Array array = ps.getConnection().createArrayOf("int8", values);
            ps.setArray(paramIndex, array);
        };
    }
}
