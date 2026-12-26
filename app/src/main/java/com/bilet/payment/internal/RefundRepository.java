package com.bilet.payment.internal;

import com.bilet.order.api.RefundReason;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class RefundRepository {

    private final JdbcClient jdbc;

    RefundRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    boolean insertIfAbsent(UUID id, UUID attemptId, UUID orderId, RefundReason reason,
            long amountMinor, Instant now) {
        OffsetDateTime nowTs = ts(now);
        int inserted = jdbc.sql(
                        "INSERT INTO refund (id, attempt_id, order_id, reason, amount_minor, status, "
                                + "try_count, next_try_at, created_at, updated_at) "
                                + "VALUES (:id, :attemptId, :orderId, :reason, :amount, 'REQUESTED', 0, :now, :now, :now) "
                                + "ON CONFLICT (attempt_id) DO NOTHING")
                .param("id", id)
                .param("attemptId", attemptId)
                .param("orderId", orderId)
                .param("reason", reason.name())
                .param("amount", amountMinor)
                .param("now", nowTs)
                .update();
        return inserted == 1;
    }

    boolean existsByAttemptId(UUID attemptId) {
        return jdbc.sql("SELECT 1 FROM refund WHERE attempt_id = :attemptId LIMIT 1")
                .param("attemptId", attemptId)
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    List<AdminRefundItem> listByStatus(RefundStatus status) {
        String sql = "SELECT id, order_id, reason, amount_minor, status, try_count, last_error FROM refund"
                + (status != null ? " WHERE status = :status" : "")
                + " ORDER BY created_at DESC, id ASC";
        var stmt = jdbc.sql(sql);
        if (status != null) {
            stmt = stmt.param("status", status.name());
        }
        return stmt.query((rs, rn) -> new AdminRefundItem(
                        rs.getObject("id", UUID.class),
                        rs.getObject("order_id", UUID.class),
                        rs.getString("reason"),
                        rs.getLong("amount_minor"),
                        rs.getString("status"),
                        rs.getInt("try_count"),
                        rs.getString("last_error")))
                .list();
    }

    Optional<RefundRow> lockById(UUID refundId) {
        return jdbc.sql(
                        "SELECT id, attempt_id, order_id, reason, amount_minor, status, try_count, next_try_at, last_error "
                                + "FROM refund WHERE id = :id FOR NO KEY UPDATE")
                .param("id", refundId)
                .query((rs, rn) -> mapRow(rs))
                .optional();
    }

    int resetForRetry(UUID refundId, Instant now) {
        OffsetDateTime nowTs = ts(now);
        return jdbc.sql(
                        "UPDATE refund SET status = 'REQUESTED', try_count = 0, next_try_at = :now, "
                                + "last_error = NULL, updated_at = :now "
                                + "WHERE id = :id AND status = 'MANUAL_REVIEW'")
                .param("now", nowTs)
                .param("id", refundId)
                .update();
    }

    List<RefundClaim> claimDue(Instant now, int limit, List<Duration> retryDelays) {
        OffsetDateTime nowTs = ts(now);
        List<RefundRow> rows = jdbc.sql(
                        "SELECT id, attempt_id, order_id, reason, amount_minor, status, try_count, next_try_at, last_error "
                                + "FROM refund WHERE status = 'REQUESTED' AND next_try_at <= :now "
                                + "ORDER BY next_try_at, id LIMIT :limit FOR NO KEY UPDATE SKIP LOCKED")
                .param("now", nowTs)
                .param("limit", limit)
                .query((rs, rn) -> mapRow(rs))
                .list();

        List<RefundClaim> claims = new ArrayList<>(rows.size());
        for (RefundRow row : rows) {
            int newTryCount = row.tryCount() + 1;
            Duration delay = RefundRetrySchedule.delayForAttempt(newTryCount, retryDelays);
            Instant nextTryAt = now.plus(delay);
            jdbc.sql(
                            "UPDATE refund SET try_count = :cnt, next_try_at = :next, updated_at = :now WHERE id = :id")
                    .param("cnt", newTryCount)
                    .param("next", ts(nextTryAt))
                    .param("now", nowTs)
                    .param("id", row.id())
                    .update();
            claims.add(new RefundClaim(row.id(), row.attemptId(), row.orderId(),
                    row.reason(), row.amountMinor(), newTryCount));
        }
        return claims;
    }

    int markSucceeded(UUID refundId, String pspRefundId, Instant now) {
        return jdbc.sql(
                        "UPDATE refund SET status = 'SUCCEEDED', psp_refund_id = :pspId, "
                                + "last_error = NULL, updated_at = :now "
                                + "WHERE id = :id AND status = 'REQUESTED'")
                .param("pspId", pspRefundId)
                .param("now", ts(now))
                .param("id", refundId)
                .update();
    }

    int markManualReview(UUID refundId, String error, Instant now) {
        return jdbc.sql(
                        "UPDATE refund SET status = 'MANUAL_REVIEW', last_error = :err, updated_at = :now "
                                + "WHERE id = :id AND status = 'REQUESTED'")
                .param("err", error)
                .param("now", ts(now))
                .param("id", refundId)
                .update();
    }

    void recordFailure(UUID refundId, String error, Instant now) {
        jdbc.sql(
                        "UPDATE refund SET last_error = :err, updated_at = :now "
                                + "WHERE id = :id AND status = 'REQUESTED'")
                .param("err", error)
                .param("now", ts(now))
                .param("id", refundId)
                .update();
    }

    private static RefundRow mapRow(ResultSet rs) throws SQLException {
        return new RefundRow(
                rs.getObject("id", UUID.class),
                rs.getObject("attempt_id", UUID.class),
                rs.getObject("order_id", UUID.class),
                RefundReason.valueOf(rs.getString("reason")),
                rs.getLong("amount_minor"),
                RefundStatus.valueOf(rs.getString("status")),
                rs.getInt("try_count"),
                rs.getTimestamp("next_try_at").toInstant(),
                rs.getString("last_error"));
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
