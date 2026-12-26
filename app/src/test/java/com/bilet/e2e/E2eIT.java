package com.bilet.e2e;

import org.junit.jupiter.api.ClassOrderer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestClassOrder;

@Tag("e2e")
@TestClassOrder(ClassOrderer.OrderAnnotation.class)
class E2eIT {

    @Nested
    @Order(1)
    class Purchase extends PurchaseScenarios {}

    @Nested
    @Order(2)
    class LostReply extends LostReplyScenarios {}

    @Nested
    @Order(3)
    class SeatReturn extends SeatReturnScenarios {}

    @Nested
    @Order(4)
    class EventCancellation extends EventCancellationScenarios {}

    @Nested
    @Order(5)
    class LatePayment extends LatePaymentScenarios {}

    @Nested
    @Order(6)
    class PspAnomaly extends PspAnomalyScenarios {}

    @Nested
    @Order(7)
    class RefundReview extends RefundReviewScenarios {}
}
