package com.bilet.identity.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.auth")
record IdentityProperties(Jwt jwt, BootstrapAdmin bootstrapAdmin) {

    IdentityProperties {
        jwt = jwt == null ? new Jwt("", "bilet", Duration.ofMinutes(60)) : jwt;
        bootstrapAdmin = bootstrapAdmin == null ? new BootstrapAdmin("", "") : bootstrapAdmin;
    }

    record Jwt(
            String secret,
            @DefaultValue("bilet") String issuer,
            @DefaultValue("60m") Duration ttl
    ) {
        Jwt {
            issuer = (issuer == null || issuer.isBlank()) ? "bilet" : issuer;
            ttl = ttl == null ? Duration.ofMinutes(60) : ttl;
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
}
