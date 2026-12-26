package com.bilet.payment;

import com.bilet.order.api.RefundReason;
import com.bilet.support.ApiClient;
import com.bilet.support.IntegrationTest;
import com.bilet.support.TestFixtures.PaidOrderFixture;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

public abstract class PaymentIntegrationTest extends IntegrationTest {

    protected record RefundDbRow(
            UUID id,
            UUID attemptId,
            UUID orderId,
            String reason,
            long amountMinor,
            String status,
            int tryCount,
            Instant nextTryAt,
            String lastError) {}

    protected static Map<String, Object> payBody(String cardToken) {
        return Map.of("cardToken", cardToken);
    }

    protected ApiClient.ApiResponse postPayment(UUID userId, UUID orderId, String key, String cardToken) {
        ApiClient client = api.asUser(userId);
        if (key != null) {
            client = client.withHeader("Idempotency-Key", key);
        }
        return client.post("/orders/" + orderId + "/payments", payBody(cardToken));
    }

    protected String orderStatus(UUID orderId) {
        return jdbc.sql("SELECT status FROM orders WHERE id = :id").param("id", orderId).query(String.class).single();
    }

    protected String orderCloseReason(UUID orderId) {
        return jdbc.sql("SELECT close_reason FROM orders WHERE id = :id").param("id", orderId).query(String.class).single();
    }

    protected UUID orderPaidAttemptId(UUID orderId) {
        return jdbc.sql("SELECT paid_attempt_id FROM orders WHERE id = :id")
                .param("id", orderId)
                .query((rs, rn) -> rs.getObject("paid_attempt_id", UUID.class))
                .optional()
                .orElse(null);
    }

    protected String attemptStatus(UUID attemptId) {
        return jdbc.sql("SELECT status FROM payment_attempt WHERE id = :id").param("id", attemptId).query(String.class).single();
    }

    protected int attemptCount(UUID orderId) {
        return jdbc.sql("SELECT count(*) FROM payment_attempt WHERE order_id = :id").param("id", orderId).query(Integer.class).single();
    }

    protected int totalAttemptCount() {
        return jdbc.sql("SELECT count(*) FROM payment_attempt").query(Integer.class).single();
    }

    protected int refundCount() {
        return jdbc.sql("SELECT count(*) FROM refund").query(Integer.class).single();
    }

    protected int ticketCount(UUID orderId) {
        return jdbc.sql("SELECT count(*) FROM ticket WHERE order_id = :id").param("id", orderId).query(Integer.class).single();
    }

    protected int validTicketCount(UUID orderId) {
        return jdbc.sql("SELECT count(*) FROM ticket WHERE order_id = :id AND status = 'VALID'")
                .param("id", orderId).query(Integer.class).single();
    }

    protected int webhookCount() {
        return jdbc.sql("SELECT count(*) FROM psp_webhook").query(Integer.class).single();
    }

    protected String webhookOutcome(String eventId) {
        return jdbc.sql("SELECT outcome FROM psp_webhook WHERE psp_event_id = :id")
                .param("id", eventId).query(String.class).single();
    }

    protected RefundDbRow singleRefundForOrder(UUID orderId) {
        return jdbc.sql("SELECT id, attempt_id, order_id, reason, amount_minor, status, try_count, next_try_at, last_error "
                        + "FROM refund WHERE order_id = :id")
                .param("id", orderId)
                .query((rs, rn) -> new RefundDbRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("attempt_id", UUID.class),
                        rs.getObject("order_id", UUID.class),
                        rs.getString("reason"),
                        rs.getLong("amount_minor"),
                        rs.getString("status"),
                        rs.getInt("try_count"),
                        rs.getTimestamp("next_try_at").toInstant(),
                        rs.getString("last_error")))
                .single();
    }

    protected UUID insertRefundSql(UUID attemptId, UUID orderId, RefundReason reason, long amountMinor, Instant nextTryAt) {
        UUID id = UUID.randomUUID();
        OffsetDateTime nowTs = ts(clock.instant());
        jdbc.sql("INSERT INTO refund (id, attempt_id, order_id, reason, amount_minor, status, try_count, next_try_at, created_at, updated_at) "
                        + "VALUES (:id, :a, :o, :r, :amt, 'REQUESTED', 0, :next, :now, :now)")
                .param("id", id).param("a", attemptId).param("o", orderId).param("r", reason.name())
                .param("amt", amountMinor).param("next", ts(nextTryAt)).param("now", nowTs).update();
        return id;
    }

    protected void markOrderRefundPendingSql(PaidOrderFixture paid, RefundReason reason, Instant at, boolean enqueueOutbox) {
        OffsetDateTime nowTs = ts(at);
        jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL WHERE hold_id = :h")
                .param("h", paid.holdId()).update();
        jdbc.sql("UPDATE ticket SET status = 'VOID', voided_at = :now WHERE order_id = :o")
                .param("now", nowTs).param("o", paid.orderId()).update();
        jdbc.sql("UPDATE orders SET status = 'REFUND_PENDING', close_reason = :r, updated_at = :now WHERE id = :o")
                .param("r", reason.name()).param("now", nowTs).param("o", paid.orderId()).update();
        if (enqueueOutbox) {
            String payload = "{\"orderId\":\"" + paid.orderId() + "\",\"attemptId\":\"" + paid.attemptId()
                    + "\",\"amountMinor\":" + paid.order().totalMinor() + ",\"reason\":\"" + reason.name() + "\"}";
            jdbc.sql("INSERT INTO outbox_event (id, type, aggregate_id, payload, occurred_at, try_count, next_try_at) "
                            + "VALUES (:id, 'order.refund-requested', :agg, CAST(:p AS jsonb), :now, 0, :now)")
                    .param("id", UUID.randomUUID()).param("agg", paid.orderId())
                    .param("p", payload).param("now", nowTs).update();
        }
    }

    protected void resetOrderAndPaymentTables() {
        jdbc.sql("UPDATE orders SET status = 'CANCELLED', paid_attempt_id = NULL").update();
        jdbc.sql("DELETE FROM psp_webhook").update();
        jdbc.sql("DELETE FROM refund").update();
        jdbc.sql("DELETE FROM payment_attempt").update();
        jdbc.sql("DELETE FROM ticket").update();
        jdbc.sql("DELETE FROM order_item").update();
        jdbc.sql("DELETE FROM orders").update();
        jdbc.sql("UPDATE event_seat SET status = 'AVAILABLE', hold_id = NULL, owner_user_id = NULL, hold_expires_at = NULL").update();
        jdbc.sql("DELETE FROM seat_hold").update();
        jdbc.sql("DELETE FROM outbox_event").update();
    }

    protected static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    protected static int raceScale() {
        return Integer.getInteger("yaris.kat", 1);
    }
}
