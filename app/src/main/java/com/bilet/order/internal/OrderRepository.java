package com.bilet.order.internal;

import com.bilet.inventory.api.HeldSeat;
import com.bilet.order.api.CloseReason;
import com.bilet.order.api.OrderStatus;
import com.bilet.order.api.OrderView;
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
class OrderRepository {

    static final String SELECT_COLUMNS = """
            id, user_id, event_id, hold_id, status, total_minor, currency,
            payment_deadline, paid_attempt_id, close_reason, created_at, updated_at
            """;

    private final JdbcClient jdbc;

    OrderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<OrderRow> lockById(UUID orderId) {
        return jdbc.sql("SELECT " + SELECT_COLUMNS + " FROM orders WHERE id = :id FOR NO KEY UPDATE")
                .param("id", orderId)
                .query(OrderRepository::mapOrderRow)
                .optional();
    }

    Optional<OrderRow> lockByIdAndUserId(UUID orderId, UUID userId) {
        return jdbc.sql("SELECT " + SELECT_COLUMNS + " FROM orders WHERE id = :id AND user_id = :userId FOR NO KEY UPDATE")
                .param("id", orderId)
                .param("userId", userId)
                .query(OrderRepository::mapOrderRow)
                .optional();
    }

    Optional<OrderRow> findById(UUID orderId) {
        return jdbc.sql("SELECT " + SELECT_COLUMNS + " FROM orders WHERE id = :id")
                .param("id", orderId)
                .query(OrderRepository::mapOrderRow)
                .optional();
    }

    Optional<OrderRow> findByIdAndUserId(UUID orderId, UUID userId) {
        return jdbc.sql("SELECT " + SELECT_COLUMNS + " FROM orders WHERE id = :id AND user_id = :userId")
                .param("id", orderId)
                .param("userId", userId)
                .query(OrderRepository::mapOrderRow)
                .optional();
    }

    Optional<OrderRow> findByHoldId(UUID holdId) {
        return jdbc.sql("SELECT " + SELECT_COLUMNS + " FROM orders WHERE hold_id = :holdId")
                .param("holdId", holdId)
                .query(OrderRepository::mapOrderRow)
                .optional();
    }

    List<OrderItemRow> findItemsByOrderId(UUID orderId) {
        return jdbc.sql("""
                SELECT id, event_seat_id, seat_label, price_minor
                FROM order_item
                WHERE order_id = :orderId
                ORDER BY id ASC
                """)
                .param("orderId", orderId)
                .query((rs, rn) -> new OrderItemRow(
                        rs.getLong("id"),
                        rs.getLong("event_seat_id"),
                        rs.getString("seat_label"),
                        rs.getLong("price_minor")))
                .list();
    }

    void insertOrder(NewOrder order) {
        jdbc.sql("""
                INSERT INTO orders (id, user_id, event_id, hold_id, status, total_minor, currency, payment_deadline, created_at, updated_at)
                VALUES (:id, :userId, :eventId, :holdId, 'PENDING_PAYMENT', :total, 'TRY', :deadline, :now, :now)
                """)
                .param("id", order.id())
                .param("userId", order.userId())
                .param("eventId", order.eventId())
                .param("holdId", order.holdId())
                .param("total", order.totalMinor())
                .param("deadline", ts(order.paymentDeadline()))
                .param("now", ts(order.createdAt()))
                .update();
    }

    void insertOrderItems(UUID orderId, List<HeldSeat> seats) {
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
    }

    int markClosed(UUID orderId, OrderStatus targetStatus, CloseReason reason, Instant now) {
        return jdbc.sql("""
                UPDATE orders
                SET status = :status, close_reason = :reason, updated_at = :now
                WHERE id = :id AND status = 'PENDING_PAYMENT'
                """)
                .param("status", targetStatus.name())
                .param("reason", reason.name())
                .param("now", ts(now))
                .param("id", orderId)
                .update();
    }

    int markPaid(UUID orderId, UUID attemptId, Instant now) {
        return jdbc.sql("""
                UPDATE orders
                SET status = 'PAID', paid_attempt_id = :attemptId, updated_at = :now
                WHERE id = :id AND status = 'PENDING_PAYMENT'
                """)
                .param("attemptId", attemptId)
                .param("now", ts(now))
                .param("id", orderId)
                .update();
    }

    int markRefundPending(UUID orderId, CloseReason reason, Instant now) {
        return jdbc.sql("""
                UPDATE orders
                SET status = 'REFUND_PENDING', close_reason = :reason, updated_at = :now
                WHERE id = :id AND status = 'PAID'
                """)
                .param("reason", reason.name())
                .param("now", ts(now))
                .param("id", orderId)
                .update();
    }

    int markRefunded(UUID orderId, UUID attemptId, Instant now) {
        return jdbc.sql("""
                UPDATE orders
                SET status = 'REFUNDED', updated_at = :now
                WHERE id = :id AND status = 'REFUND_PENDING' AND paid_attempt_id = :attemptId
                """)
                .param("now", ts(now))
                .param("id", orderId)
                .param("attemptId", attemptId)
                .update();
    }

    static OrderRow mapOrderRow(ResultSet rs, int rowNum) throws SQLException {
        String rawClose = rs.getString("close_reason");
        return new OrderRow(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getObject("event_id", UUID.class),
                rs.getObject("hold_id", UUID.class),
                OrderStatus.valueOf(rs.getString("status")),
                rs.getLong("total_minor"),
                rs.getString("currency"),
                rs.getObject("payment_deadline", OffsetDateTime.class).toInstant(),
                rs.getObject("paid_attempt_id", UUID.class),
                rawClose != null ? CloseReason.valueOf(rawClose) : null,
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant());
    }

    static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    record OrderRow(
            UUID id,
            UUID userId,
            UUID eventId,
            UUID holdId,
            OrderStatus status,
            long totalMinor,
            String currency,
            Instant paymentDeadline,
            UUID paidAttemptId,
            CloseReason closeReason,
            Instant createdAt,
            Instant updatedAt
    ) {
        OrderView toView() {
            return new OrderView(id, userId, eventId, status, totalMinor, paymentDeadline, paidAttemptId);
        }
    }

    record NewOrder(
            UUID id,
            UUID userId,
            UUID eventId,
            UUID holdId,
            long totalMinor,
            Instant paymentDeadline,
            Instant createdAt
    ) {}

    record OrderItemRow(long id, long eventSeatId, String seatLabel, long priceMinor) {}
}
