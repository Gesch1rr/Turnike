package com.bilet.messaging.api;

import java.util.UUID;

public interface ProcessedMessages {
    boolean markIfNew(String consumer, UUID messageId);
}
