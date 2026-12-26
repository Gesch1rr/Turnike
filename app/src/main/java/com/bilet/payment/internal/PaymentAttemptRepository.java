package com.bilet.payment.internal;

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
class PaymentAttemptRepository {

    private static final String ATTEMPT_COLUMNS =
            "id, order_id, client_key, request_hash, status, amount_minor, captured_minor, "
                    + "psp_payment_id, decline_code, check_count, next_check_at, needs_review, created_at";

    record AttemptCounts(int total, int open) {}

    private final JdbcClient jdbc;

    PaymentAttemptRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<PaymentAttemptRow> findByOrderAndKey(UUID orderId, String clientKey) {
        return jdbc.sql("SELECT " + ATTEMPT_COLUMNS + " FROM payment_attempt "
                        + "WHERE order_id = :orderId AND client_key = :key")
                .param("orderId", orderId)
                .param("key", clientKey)
                .query((rs, rn) -> mapRow(rs))
                .optional();
    }

    AttemptCounts countForOrder(UUID orderId) {
        return jdbc.sql(
                        "SELECT count(*) AS total, "
                                + "count(*) FILTER (WHERE status IN ('INITIATED', 'PENDING')) AS open_cnt "
                                + "FROM payment_attempt WHERE order_id = :orderId")
                .param("orderId", orderId)
                .query((rs, rn) -> new AttemptCounts(rs.getInt("total"), rs.getInt("open_cnt")))
                .single();
    }

    void insert(UUID id, UUID orderId, String clientKey, String requestHash, long amountMinor,
            Instant nextCheckAt, Instant now) {
        OffsetDateTime nowTs = ts(now);
        jdbc.sql(
                        "INSERT INTO payment_attempt (id, order_id, client_key, request_hash, status, amount_minor, "
                                + "check_count, next_check_at, needs_review, created_at, updated_at) "
                                + "VALUES (:id, :orderId, :key, :hash, 'INITIATED', :amount, 0, :next, false, :now, :now)")
                .param("id", id)
                .param("orderId", orderId)
                .param("key", clientKey)
                .param("hash", requestHash)
                .param("amount", amountMinor)
                .param("next", ts(nextCheckAt))
                .param("now", nowTs)
                .update();
    }

    Optional<UUID> findOrderIdById(UUID attemptId) {
        return jdbc.sql("SELECT order_id FROM payment_attempt WHERE id = :id")
                .param("id", attemptId)
                .query(UUID.class)
                .optional();
    }

    Optional<PaymentAttemptRow> findById(UUID attemptId) {
        return jdbc.sql("SELECT " + ATTEMPT_COLUMNS + " FROM payment_attempt WHERE id = :id")
                .param("id", attemptId)
                .query((rs, rn) -> mapRow(rs))
                .optional();
    }

    Optional<PaymentAttemptRow> lockById(UUID attemptId) {
        return jdbc.sql("SELECT " + ATTEMPT_COLUMNS + " FROM payment_attempt WHERE id = :id FOR NO KEY UPDATE")
                .param("id", attemptId)
                .query((rs, rn) -> mapRow(rs))
                .optional();
    }

    void updateCaptured(UUID attemptId, long capturedMinor, String pspPaymentId, Instant now) {
        jdbc.sql(
                        "UPDATE payment_attempt "
                                + "SET status = 'CAPTURED', captured_minor = :captured, "
                                + "psp_payment_id = COALESCE(:pspId, psp_payment_id), "
                                + "decline_code = NULL, updated_at = :now "
                                + "WHERE id = :id")
                .param("captured", capturedMinor)
                .param("pspId", pspPaymentId)
                .param("now", ts(now))
                .param("id", attemptId)
                .update();
    }

    void updateNonCaptured(UUID attemptId, PaymentAttemptStatus status, String pspPaymentId,
            String declineCode, Instant now) {
        jdbc.sql(
                        "UPDATE payment_attempt "
                                + "SET status = :status, psp_payment_id = COALESCE(:pspId, psp_payment_id), "
                                + "decline_code = CASE WHEN :status = 'DECLINED' THEN :decline ELSE decline_code END, "
                                + "updated_at = :now "
                                + "WHERE id = :id")
                .param("status", status.name())
                .param("pspId", pspPaymentId)
                .param("decline", declineCode)
                .param("now", ts(now))
                .param("id", attemptId)
                .update();
    }

    List<PaymentAttemptItem> findByOrder(UUID orderId) {
        return jdbc.sql(
                        "SELECT id, status, decline_code, created_at FROM payment_attempt "
                                + "WHERE order_id = :orderId ORDER BY created_at ASC, id ASC")
                .param("orderId", orderId)
                .query((rs, rn) -> new PaymentAttemptItem(
                        rs.getObject("id", UUID.class),
                        rs.getString("status"),
                        rs.getString("decline_code"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    Optional<UUID> findOpenAttemptId(UUID orderId) {
        return jdbc.sql(
                        "SELECT id FROM payment_attempt "
                                + "WHERE order_id = :orderId AND status IN ('INITIATED', 'PENDING') LIMIT 1")
                .param("orderId", orderId)
                .query(UUID.class)
                .optional();
    }

    List<ReconcileClaim> claimDueForReconcile(
            Instant now,
            int limit,
            List<Duration> retryDelays,
            Duration needsReviewAfter,
            Duration reviewInterval) {
        OffsetDateTime nowTs = ts(now);
        var selected = jdbc.sql(
                        "SELECT id, order_id, check_count, created_at, needs_review FROM payment_attempt "
                                + "WHERE status IN ('INITIATED', 'PENDING') AND next_check_at <= :now "
                                + "ORDER BY next_check_at, id LIMIT :limit FOR NO KEY UPDATE SKIP LOCKED")
                .param("now", nowTs)
                .param("limit", limit)
                .query((rs, rn) -> new Object[]{
                        rs.getObject("id", UUID.class),
                        rs.getObject("order_id", UUID.class),
                        rs.getInt("check_count"),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getBoolean("needs_review")
                })
                .list();

        List<ReconcileClaim> claims = new ArrayList<>(selected.size());
        for (Object[] row : selected) {
            UUID id = (UUID) row[0];
            UUID orderId = (UUID) row[1];
            int newCheckCount = ((Integer) row[2]) + 1;
            Instant createdAt = (Instant) row[3];
            boolean alreadyReview = (Boolean) row[4];

            boolean pastReviewAge = !now.isBefore(createdAt.plus(needsReviewAfter));
            boolean needsReview = alreadyReview || pastReviewAge;
            boolean newlyFlagged = !alreadyReview && pastReviewAge;
            Duration nextDelay = needsReview
                    ? reviewInterval
                    : retryDelays.get(Math.min(newCheckCount, retryDelays.size() - 1));
            Instant nextCheckAt = now.plus(nextDelay);

            jdbc.sql(
                            "UPDATE payment_attempt "
                                    + "SET check_count = :cnt, next_check_at = :next, needs_review = :nr, updated_at = :now "
                                    + "WHERE id = :id")
                    .param("cnt", newCheckCount)
                    .param("next", ts(nextCheckAt))
                    .param("nr", needsReview)
                    .param("now", nowTs)
                    .param("id", id)
                    .update();

            claims.add(new ReconcileClaim(id, orderId, createdAt, newCheckCount, newlyFlagged));
        }
        return claims;
    }

    private static PaymentAttemptRow mapRow(ResultSet rs) throws SQLException {
        Long captured = rs.getObject("captured_minor") != null ? rs.getLong("captured_minor") : null;
        return new PaymentAttemptRow(
                rs.getObject("id", UUID.class),
                rs.getObject("order_id", UUID.class),
                rs.getString("client_key"),
                rs.getString("request_hash"),
                PaymentAttemptStatus.valueOf(rs.getString("status")),
                rs.getLong("amount_minor"),
                captured,
                rs.getString("psp_payment_id"),
                rs.getString("decline_code"),
                rs.getInt("check_count"),
                rs.getTimestamp("next_check_at").toInstant(),
                rs.getBoolean("needs_review"),
                rs.getTimestamp("created_at").toInstant());
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
