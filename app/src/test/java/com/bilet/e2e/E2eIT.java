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
}
