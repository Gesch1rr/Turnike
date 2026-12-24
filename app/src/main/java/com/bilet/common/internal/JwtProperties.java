package com.bilet.common.internal;

import java.nio.charset.StandardCharsets;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.auth.jwt")
record JwtProperties(String secret, String issuer) {
    private static final int MIN_SECRET_BYTES = 32;

    JwtProperties {
        if (secret == null || secret.isBlank() || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("JWT_SECRET must be at least 32 UTF-8 bytes");
        }
        issuer = (issuer == null || issuer.isBlank()) ? "bilet" : issuer;
    }
}
