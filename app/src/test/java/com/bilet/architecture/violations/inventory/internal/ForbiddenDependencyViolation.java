package com.bilet.architecture.violations.inventory.internal;

import com.bilet.order.api.OrderStatus;

class ForbiddenDependencyViolation {
    OrderStatus status() {
        return OrderStatus.PAID;
    }
}
