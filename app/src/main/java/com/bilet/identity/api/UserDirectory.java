package com.bilet.identity.api;

import java.util.UUID;

public interface UserDirectory {
    String emailOf(UUID userId);
}
