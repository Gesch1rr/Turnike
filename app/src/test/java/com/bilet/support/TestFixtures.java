package com.bilet.support;

import com.bilet.common.api.Role;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class TestFixtures {

    private TestFixtures() {}

    public record UserFixture(UUID id, String email, Role role) {}

    public record EventFixture(
            UUID id,
            String name,
            Instant startsAt,
            Instant salesOpenAt,
            Instant salesCloseAt,
            int maxSeatsPerUser,
            List<Long> seatIds) {
        public long seatId(int oneBasedNumber) {
            return seatIds.get(oneBasedNumber - 1);
        }
    }

    public record HoldFixture(
            UUID id,
            EventFixture event,
            UserFixture user,
            List<Long> seatIds,
            Instant expiresAt) {}

    public record OrderFixture(
            UUID id,
            HoldFixture hold,
            long totalMinor,
            Instant paymentDeadline,
            List<Long> orderItemIds) {
        public UUID eventId() { return hold.event().id(); }
        public UUID userId() { return hold.user().id(); }
        public UUID holdId() { return hold.id(); }
    }

    public record AttemptFixture(
            UUID id,
            OrderFixture order,
            String clientKey,
            long amountMinor) {
        public UUID orderId() { return order.id(); }
        public UUID userId() { return order.userId(); }
        public UUID eventId() { return order.eventId(); }
    }

    public record PaidOrderFixture(
            OrderFixture order,
            UUID attemptId,
            String pspPaymentId,
            List<String> ticketCodes,
            UUID outboxEventId) {
        public UUID orderId() { return order.id(); }
        public UUID userId() { return order.userId(); }
        public UUID eventId() { return order.eventId(); }
        public UUID holdId() { return order.holdId(); }
    }
}
