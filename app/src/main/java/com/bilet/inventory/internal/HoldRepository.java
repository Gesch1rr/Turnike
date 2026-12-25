package com.bilet.inventory.internal;

import com.bilet.inventory.api.HoldStatus;
import com.bilet.inventory.api.HoldView;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class HoldRepository {

    private final JdbcClient jdbc;

    HoldRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<UUID> expireUserActiveHolds(UUID userId, UUID eventId, Instant now) {
        return jdbc.sql("""
                UPDATE seat_hold
                SET status = 'EXPIRED', updated_at = :now
                WHERE user_id = :userId AND event_id = :eventId AND status = 'ACTIVE' AND expires_at <= :now
                RETURNING id
                """)
                .param("now", ts(now))
                .param("userId", userId)
                .param("eventId", eventId)
                .query(UUID.class)
                .list();
    }

    Optional<UUID> insertHoldIfNoLive(UUID holdId, UUID eventId, UUID userId, int seatCount, Instant expiresAt, Instant now) {
        return jdbc.sql("""
                INSERT INTO seat_hold (id, event_id, user_id, seat_count, status, expires_at, created_at, updated_at)
                VALUES (:id, :eventId, :userId, :seatCount, 'ACTIVE', :expiresAt, :now, :now)
                ON CONFLICT (user_id, event_id) WHERE status IN ('ACTIVE', 'CHECKED_OUT') DO NOTHING
                RETURNING id
                """)
                .param("id", holdId)
                .param("eventId", eventId)
                .param("userId", userId)
                .param("seatCount", seatCount)
                .param("expiresAt", ts(expiresAt))
                .param("now", ts(now))
                .query(UUID.class)
                .optional();
    }

    Optional<HoldView> findLiveHold(UUID userId, UUID eventId) {
        return jdbc.sql("""
                SELECT id, event_id, user_id, seat_count, status, expires_at
                FROM seat_hold
                WHERE user_id = :userId AND event_id = :eventId AND status IN ('ACTIVE', 'CHECKED_OUT')
                """)
                .param("userId", userId)
                .param("eventId", eventId)
                .query(HoldRepository::mapHoldView)
                .optional();
    }

    Optional<HoldView> findHoldForUser(UUID holdId, UUID userId) {
        return jdbc.sql("""
                SELECT id, event_id, user_id, seat_count, status, expires_at
                FROM seat_hold
                WHERE id = :holdId AND user_id = :userId
                """)
                .param("holdId", holdId)
                .param("userId", userId)
                .query(HoldRepository::mapHoldView)
                .optional();
    }

    Optional<HoldView> lockHoldForUser(UUID holdId, UUID userId) {
        return jdbc.sql("""
                SELECT id, event_id, user_id, seat_count, status, expires_at
                FROM seat_hold
                WHERE id = :holdId AND user_id = :userId
                FOR NO KEY UPDATE
                """)
                .param("holdId", holdId)
                .param("userId", userId)
                .query(HoldRepository::mapHoldView)
                .optional();
    }

    Optional<HoldView> lockHoldById(UUID holdId) {
        return jdbc.sql("""
                SELECT id, event_id, user_id, seat_count, status, expires_at
                FROM seat_hold
                WHERE id = :holdId
                FOR NO KEY UPDATE
                """)
                .param("holdId", holdId)
                .query(HoldRepository::mapHoldView)
                .optional();
    }

    int markHoldStatus(UUID holdId, HoldStatus target, Instant now) {
        return jdbc.sql("UPDATE seat_hold SET status = :status, updated_at = :now WHERE id = :holdId")
                .param("status", target.name())
                .param("now", ts(now))
                .param("holdId", holdId)
                .update();
    }

    int markHoldCheckedOut(UUID holdId, Instant now) {
        return jdbc.sql("""
                UPDATE seat_hold
                SET status = 'CHECKED_OUT', updated_at = :now
                WHERE id = :holdId AND status = 'ACTIVE' AND expires_at > :now
                """)
                .param("now", ts(now))
                .param("holdId", holdId)
                .update();
    }

    Optional<Integer> markHoldConsumed(UUID holdId, Instant now) {
        return jdbc.sql("""
                UPDATE seat_hold
                SET status = 'CONSUMED', updated_at = :now
                WHERE id = :holdId AND status = 'CHECKED_OUT'
                RETURNING seat_count
                """)
                .param("now", ts(now))
                .param("holdId", holdId)
                .query(Integer.class)
                .optional();
    }

    int closeHoldIfLive(UUID holdId, HoldStatus end, Instant now) {
        return jdbc.sql("""
                UPDATE seat_hold
                SET status = :endStatus, updated_at = :now
                WHERE id = :holdId AND status IN ('ACTIVE', 'CHECKED_OUT')
                """)
                .param("endStatus", end.name())
                .param("now", ts(now))
                .param("holdId", holdId)
                .update();
    }

    List<UUID> findExpiredActiveHoldPage(Instant now, UUID after, int limit) {
        if (after == null) {
            return jdbc.sql("""
                    SELECT id FROM seat_hold
                    WHERE status = 'ACTIVE' AND expires_at <= :now
                    ORDER BY id
                    LIMIT :limit
                    """)
                    .param("now", ts(now))
                    .param("limit", limit)
                    .query(UUID.class)
                    .list();
        }
        return jdbc.sql("""
                SELECT id FROM seat_hold
                WHERE status = 'ACTIVE' AND expires_at <= :now AND id > :after
                ORDER BY id
                LIMIT :limit
                """)
                .param("now", ts(now))
                .param("after", after)
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    int expireHoldIfDue(UUID holdId, Instant now) {
        return jdbc.sql("""
                UPDATE seat_hold
                SET status = 'EXPIRED', updated_at = :now
                WHERE id = :holdId AND status = 'ACTIVE' AND expires_at <= :now
                """)
                .param("now", ts(now))
                .param("holdId", holdId)
                .update();
    }

    private static HoldView mapHoldView(ResultSet rs, int rowNum) throws SQLException {
        return new HoldView(
                rs.getObject("id", UUID.class),
                rs.getObject("event_id", UUID.class),
                rs.getObject("user_id", UUID.class),
                HoldStatus.valueOf(rs.getString("status")),
                rs.getObject("expires_at", OffsetDateTime.class).toInstant(),
                rs.getInt("seat_count"));
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
