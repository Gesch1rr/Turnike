package com.bilet.identity.internal;

import com.bilet.common.api.Role;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class JwtTokenIssuer {

    private final byte[] secretBytes;
    private final String issuer;
    private final Duration ttl;
    private final Clock clock;

    JwtTokenIssuer(IdentityProperties properties, Clock clock) {
        this.secretBytes = properties.jwt().secret().getBytes(StandardCharsets.UTF_8);
        this.issuer = properties.jwt().issuer();
        this.ttl = properties.jwt().ttl();
        this.clock = clock;
    }

    IssuedToken issue(UUID userId, Role role) {
        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plus(ttl);
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(userId.toString())
                    .issuer(issuer)
                    .claim("role", role.name())
                    .issueTime(Date.from(issuedAt))
                    .expirationTime(Date.from(expiresAt))
                    .build();
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner(secretBytes));
            return new IssuedToken(jwt.serialize(), expiresAt);
        } catch (JOSEException ex) {
            throw new IllegalStateException("Failed to sign JWT", ex);
        }
    }

    record IssuedToken(String accessToken, Instant expiresAt) {}
}
