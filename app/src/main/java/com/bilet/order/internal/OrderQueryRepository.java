package com.bilet.order.internal;

import com.bilet.order.api.OverdueOrder;
import com.bilet.order.api.RefundCandidate;
import com.bilet.order.api.RefundReason;
import com.bilet.order.internal.OrderRepository.OrderRow;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class OrderQueryRepository {

    private static final UUID MIN_UUID = new UUID(0L, 0L);

    private final JdbcClient jdbc;

    OrderQueryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<OrderRow> findPageByUser(UUID userId, OrderCursor cursor, int limit) {
        if (cursor == null) {
            return jdbc.sql("SELECT " + OrderRepository.SELECT_COLUMNS
                            + " FROM orders WHERE user_id = :userId ORDER BY created_at DESC, id ASC LIMIT :lim")
                    .param("userId", userId)
                    .param("lim", limit)
                    .query(OrderRepository::mapOrderRow)
                    .list();
        }
        return jdbc.sql("SELECT " + OrderRepository.SELECT_COLUMNS
                        + " FROM orders WHERE user_id = :userId"
                        + " AND (created_at < :cCreatedAt OR (created_at = :cCreatedAt AND id > :cId))"
                        + " ORDER BY created_at DESC, id ASC LIMIT :lim")
                .param("userId", userId)
                .param("cCreatedAt", OrderRepository.ts(cursor.createdAt()))
                .param("cId", cursor.id())
                .param("lim", limit)
                .query(OrderRepository::mapOrderRow)
                .list();
    }

    List<OverdueOrder> findOverdue(Instant now, UUID after, int limit) {
        return jdbc.sql("""
                SELECT id, payment_deadline FROM orders
                WHERE status = 'PENDING_PAYMENT' AND payment_deadline <= :now AND id > :after
                ORDER BY id ASC LIMIT :lim
                """)
                .param("now", OrderRepository.ts(now))
                .param("after", after != null ? after : MIN_UUID)
                .param("lim", limit)
                .query(OrderQueryRepository::mapOverdue)
                .list();
    }

    List<RefundCandidate> findRefundPending(Instant olderThan, UUID after, int limit) {
        return jdbc.sql("""
                SELECT id, paid_attempt_id, total_minor, close_reason FROM orders
                WHERE status = 'REFUND_PENDING' AND updated_at < :olderThan AND id > :after
                ORDER BY id ASC LIMIT :lim
                """)
                .param("olderThan", OrderRepository.ts(olderThan))
                .param("after", after != null ? after : MIN_UUID)
                .param("lim", limit)
                .query(OrderQueryRepository::mapRefundCandidate)
                .list();
    }

    List<UUID> findActiveIdsByEvent(UUID eventId, UUID after, int limit) {
        return jdbc.sql("""
                SELECT id FROM orders
                WHERE event_id = :eventId AND status IN ('PENDING_PAYMENT', 'PAID') AND id > :after
                ORDER BY id ASC LIMIT :lim
                """)
                .param("eventId", eventId)
                .param("after", after != null ? after : MIN_UUID)
                .param("lim", limit)
                .query(UUID.class)
                .list();
    }

    private static OverdueOrder mapOverdue(ResultSet rs, int rowNum) throws SQLException {
        return new OverdueOrder(
                rs.getObject("id", UUID.class),
                rs.getObject("payment_deadline", OffsetDateTime.class).toInstant());
    }

    private static RefundCandidate mapRefundCandidate(ResultSet rs, int rowNum) throws SQLException {
        return new RefundCandidate(
                rs.getObject("id", UUID.class),
                rs.getObject("paid_attempt_id", UUID.class),
                rs.getLong("total_minor"),
                RefundReason.valueOf(rs.getString("close_reason")));
    }
}
