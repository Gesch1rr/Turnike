package com.bilet.payment;

import com.bilet.support.ApiClient;
import java.util.List;
import java.util.Map;
import java.util.UUID;

abstract class PaymentOrderFlowSupport extends PaymentIntegrationTest {

    protected ApiClient.ApiResponse requestHold(UUID userId, UUID eventId, List<Long> seatIds) {
        return api.asUser(userId).post("/events/" + eventId + "/holds", Map.of("seatIds", seatIds));
    }

    protected ApiClient.ApiResponse requestOrder(UUID userId, UUID holdId) {
        return api.asUser(userId).post("/orders", Map.of("holdId", holdId.toString()));
    }

    protected ApiClient.ApiResponse cancelOrder(UUID userId, UUID orderId, String expectedStatus) {
        return api.asUser(userId).post("/orders/" + orderId + "/cancel", Map.of("expectedStatus", expectedStatus));
    }

    protected ApiClient.ApiResponse cancelEvent(UUID adminId, UUID eventId) {
        return api.asAdmin(adminId).post("/admin/events/" + eventId + "/cancel", null);
    }

    protected static UUID uuidField(ApiClient.ApiResponse response, String field) {
        return UUID.fromString(response.json().get(field).asString());
    }

    protected String seatStatus(long seatId) {
        return jdbc.sql("SELECT status FROM event_seat WHERE id = :id").param("id", seatId).query(String.class).single();
    }

    protected List<String> seatStatuses(List<Long> seatIds) {
        return seatIds.stream().map(this::seatStatus).toList();
    }

    protected UUID seatHoldId(long seatId) {
        return jdbc.sql("SELECT hold_id FROM event_seat WHERE id = :id").param("id", seatId).query(UUID.class).single();
    }

    protected String holdStatus(UUID holdId) {
        return jdbc.sql("SELECT status FROM seat_hold WHERE id = :id").param("id", holdId).query(String.class).single();
    }

    protected int refundCount(UUID orderId) {
        return jdbc.sql("SELECT count(*) FROM refund WHERE order_id = :id")
                .param("id", orderId).query(Integer.class).single();
    }

    protected int capturedAttemptCount(UUID orderId) {
        return jdbc.sql("SELECT count(*) FROM payment_attempt WHERE order_id = :id AND status = 'CAPTURED'")
                .param("id", orderId).query(Integer.class).single();
    }

    protected int outboxCount(String type, UUID aggregateId) {
        return jdbc.sql("SELECT count(*) FROM outbox_event WHERE type = :type AND aggregate_id = :id")
                .param("type", type).param("id", aggregateId).query(Integer.class).single();
    }

    protected int unpublishedCount(String type, UUID aggregateId) {
        return jdbc.sql("SELECT count(*) FROM outbox_event "
                        + "WHERE type = :type AND aggregate_id = :id AND published_at IS NULL")
                .param("type", type).param("id", aggregateId).query(Integer.class).single();
    }
}
