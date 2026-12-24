package com.bilet.architecture.violations.messaging.internal;

import com.bilet.messaging.api.DomainEvent;
import com.bilet.messaging.api.Outbox;
import java.time.Instant;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

class MandatoryPropagationViolations {

    static class MissingMandatoryOutbox implements Outbox {
        @Override
        public void append(DomainEvent event, Instant now) {}
    }

    static class ValidMandatoryOutbox implements Outbox {
        @Override
        @Transactional(propagation = Propagation.MANDATORY)
        public void append(DomainEvent event, Instant now) {}
    }
}
