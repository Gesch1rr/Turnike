package com.bilet.identity.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.auth")
record IdentityProperties(Jwt jwt, BootstrapAdmin bootstrapAdmin, Refresh refresh) {

    IdentityProperties {
        jwt = jwt == null ? new Jwt("", "bilet", Duration.ofMinutes(15)) : jwt;
        bootstrapAdmin = bootstrapAdmin == null ? new BootstrapAdmin("", "") : bootstrapAdmin;
        refresh = refresh == null
                ? new Refresh(Duration.ofDays(7), Duration.ofSeconds(10), true, 1000)
                : refresh;
    }

    record Jwt(
            String secret,
            @DefaultValue("bilet") String issuer,
            @DefaultValue("15m") Duration ttl
    ) {
        Jwt {
            issuer = (issuer == null || issuer.isBlank()) ? "bilet" : issuer;
            ttl = ttl == null ? Duration.ofMinutes(15) : ttl;
        }
    }

    record BootstrapAdmin(
            @DefaultValue("") String email,
            @DefaultValue("") String password
    ) {
        BootstrapAdmin {
            email = email == null ? "" : email;
            password = password == null ? "" : password;
        }
    }

    record Refresh(
            @DefaultValue("7d") Duration ttl,
            @DefaultValue("10s") Duration reuseGrace,
            @DefaultValue("true") boolean cookieSecure,
            @DefaultValue("1000") int cleanupBatchSize
    ) {
        Refresh {
            ttl = ttl == null ? Duration.ofDays(7) : ttl;
            reuseGrace = reuseGrace == null ? Duration.ofSeconds(10) : reuseGrace;
            cleanupBatchSize = cleanupBatchSize <= 0 ? 1000 : cleanupBatchSize;
        }
    }
}
