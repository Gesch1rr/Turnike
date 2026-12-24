package com.bilet.architecture.violations.inventory.internal;

class ForeignTableSqlViolation {
    String sql() {
        return "SELECT id FROM orders WHERE hold_id = :holdId";
    }
}
