package com.bilet.order;

import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
import com.bilet.order.api.ConfirmResult;
import com.bilet.order.api.OrderPaymentApi;
import com.bilet.order.api.OrderQueryApi;
import com.bilet.order.api.RefundReason;
import com.bilet.support.IntegrationTest;
import com.bilet.ticketing.api.TicketingApi;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

abstract class OrderTestSupport extends IntegrationTest {

    @Autowired
    protected OrderPaymentApi orderPaymentApi;

    @Autowired
    protected OrderQueryApi orderQueryApi;

    @Autowired
    protected TicketingApi ticketingApi;

    @Autowired
    protected RetryingTransaction retryingTransaction;

    @Autowired
    protected TransactionTemplate txTemplate;

    protected int raceScale() {
        return Math.max(1, Integer.getInteger("yaris.kat", 1));
    }

    protected static Map<String, Object> createOrderBody(UUID holdId) {
        return Map.of("holdId", holdId.toString());
    }

    protected static Map<String, Object> cancelBody(String expectedStatus) {
        return Map.of("expectedStatus", expectedStatus);
    }

    protected static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    protected ConfirmResult captureAndConfirm(UUID orderId, UUID attemptId, long capturedMinor, Instant now) {
        return retryingTransaction.run(ErrorCode.BUSY, () -> {
            orderPaymentApi.lock(orderId);
            jdbc.sql("UPDATE payment_attempt SET status = 'CAPTURED', captured_minor = :amt, updated_at = :now WHERE id = :id")
                    .param("amt", capturedMinor)
                    .param("now", ts(now))
                    .param("id", attemptId)
                    .update();
            ConfirmResult result = orderPaymentApi.confirm(orderId, attemptId, capturedMinor, now);
            if (result instanceof ConfirmResult.Rejected rejected) {
                insertRefundSql(attemptId, orderId, rejected.reason(), capturedMinor, now);
            }
            return result;
        });
    }

    protected void insertRefundSql(UUID attemptId, UUID orderId, RefundReason reason, long amountMinor, Instant now) {
        jdbc.sql("""
                INSERT INTO refund (id, attempt_id, order_id, reason, amount_minor, status, try_count, next_try_at, created_at, updated_at)
                VALUES (:id, :attemptId, :orderId, :reason, :amount, 'REQUESTED', 0, :now, :now, :now)
                ON CONFLICT (attempt_id) DO NOTHING
                """)
                .param("id", UUID.randomUUID())
                .param("attemptId", attemptId)
                .param("orderId", orderId)
                .param("reason", reason.name())
                .param("amount", amountMinor)
                .param("now", ts(now))
                .update();
    }

    protected String orderStatus(UUID orderId) {
        return jdbc.sql("SELECT status FROM orders WHERE id = :id")
                .param("id", orderId)
                .query(String.class)
                .single();
    }

    protected String orderCloseReason(UUID orderId) {
        return jdbc.sql("SELECT close_reason FROM orders WHERE id = :id")
                .param("id", orderId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    protected String seatStatus(long seatId) {
        return jdbc.sql("SELECT status FROM event_seat WHERE id = :id")
                .param("id", seatId)
                .query(String.class)
                .single();
    }

    protected int outboxCount(String type, UUID aggregateId) {
        Integer count = jdbc.sql("SELECT count(*) FROM outbox_event WHERE type = :type AND aggregate_id = :aggId")
                .param("type", type)
                .param("aggId", aggregateId)
                .query(Integer.class)
                .single();
        return count != null ? count : 0;
    }

    protected int ticketCount(UUID orderId, String status) {
        Integer count = jdbc.sql("SELECT count(*) FROM ticket WHERE order_id = :id AND status = :status")
                .param("id", orderId)
                .param("status", status)
                .query(Integer.class)
                .single();
        return count != null ? count : 0;
    }

    protected int refundCount(UUID orderId, String reason) {
        Integer count = jdbc.sql("SELECT count(*) FROM refund WHERE order_id = :id AND reason = :reason")
                .param("id", orderId)
                .param("reason", reason)
                .query(Integer.class)
                .single();
        return count != null ? count : 0;
    }
}
