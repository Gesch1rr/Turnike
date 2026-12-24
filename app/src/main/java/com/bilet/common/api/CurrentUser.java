package com.bilet.common.api;

import java.util.UUID;

public record CurrentUser(UUID id, Role role) {}
