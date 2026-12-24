package com.bilet.architecture.violations.catalog.internal;

import com.bilet.architecture.violations.order.internal.PublicInternalViolation;

class CrossModuleInternalAccessViolation {
    void leak() {
        PublicInternalViolation.ping();
    }
}
