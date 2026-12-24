package com.bilet.architecture.violations.order.internal;

class ForUpdateSqlViolation {
    String sql() {
        return "SELECT id FROM orders WHERE id = :id FOR UPDATE";
    }
}
