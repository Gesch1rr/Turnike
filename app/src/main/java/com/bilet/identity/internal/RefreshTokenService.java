package com.bilet.identity.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
import com.bilet.common.api.Role;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class RefreshTokenService {

    static final String COOKIE_NAME = "turnike_rt";

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);
    private static final String COOKIE_PATH = "/api/v1/auth";
    private static final int TOKEN_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final String INSERT_SQL =
            "INSERT INTO refresh_token (id, user_id, token_hash, expires_at, created_at) "
                    + "VALUES (:id, :userId, :hash, :expiresAt, :now)";

    private static final String ROTATE_SQL =
            "UPDATE refresh_token SET rotated_at = :now "
                    + "WHERE token_hash = :hash AND rotated_at IS NULL AND revoked_at IS NULL AND expires_at > :now "
                    + "RETURNING user_id";

    private static final String FIND_SQL =
            "SELECT user_id, expires_at, rotated_at, revoked_at FROM refresh_token WHERE token_hash = :hash";

    private static final String LOCK_USER_SQL =
            "SELECT u.role FROM app_user u JOIN refresh_token t ON t.user_id = u.id "
                    + "WHERE t.token_hash = :hash FOR NO KEY UPDATE OF u";

    private static final String REVOKE_ONE_SQL =
            "UPDATE refresh_token SET revoked_at = :now WHERE token_hash = :hash AND revoked_at IS NULL";

    private static final String REVOKE_ALL_SQL =
            "UPDATE refresh_token SET revoked_at = :now WHERE user_id = :userId AND revoked_at IS NULL";

    private final JdbcClient jdbc;
    private final RetryingTransaction retryingTransaction;
    private final JwtTokenIssuer tokenIssuer;
    private final IdentityProperties properties;
    private final Clock clock;

    RefreshTokenService(
            JdbcClient jdbc,
            RetryingTransaction retryingTransaction,
            JwtTokenIssuer tokenIssuer,
            IdentityProperties properties,
            Clock clock
    ) {
        this.jdbc = jdbc;
        this.retryingTransaction = retryingTransaction;
        this.tokenIssuer = tokenIssuer;
        this.properties = properties;
        this.clock = clock;
    }

    String issue(UUID userId) {
        return retryingTransaction.run(ErrorCode.BUSY, () -> insertToken(userId, clock.instant()));
    }

    TokenPair rotate(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new ApiException(ErrorCode.INVALID_REFRESH_TOKEN);
        }
        String hash = EmailNormalizer.sha256Hex(rawToken);
        RotateOutcome outcome = retryingTransaction.run(ErrorCode.BUSY, () -> rotateInTx(hash));
        if (outcome.reusedUserId() != null) {
            log.warn("Refresh token reuse detected for user {}; revoked all refresh tokens", outcome.reusedUserId());
        }
        if (outcome.tokens() == null) {
            throw new ApiException(ErrorCode.INVALID_REFRESH_TOKEN);
        }
        return outcome.tokens();
    }

    void revoke(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return;
        }
        String hash = EmailNormalizer.sha256Hex(rawToken);
        retryingTransaction.run(ErrorCode.BUSY, () -> {
            jdbc.sql(REVOKE_ONE_SQL)
                    .param("now", ts(clock.instant()))
                    .param("hash", hash)
                    .update();
            return null;
        });
    }

    ResponseCookie cookie(String rawToken) {
        return cookie(rawToken, properties.refresh().ttl());
    }

    ResponseCookie clearCookie() {
        return cookie("", Duration.ZERO);
    }

    private ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(COOKIE_NAME, value)
                .httpOnly(true)
                .secure(properties.refresh().cookieSecure())
                .sameSite("Strict")
                .path(COOKIE_PATH)
                .maxAge(maxAge)
                .build();
    }

    private RotateOutcome rotateInTx(String tokenHash) {
        Optional<Role> role = jdbc.sql(LOCK_USER_SQL)
                .param("hash", tokenHash)
                .query(String.class)
                .optional()
                .map(Role::valueOf);
        if (role.isEmpty()) {
            return new RotateOutcome(null, null);
        }
        Instant now = clock.instant();
        OffsetDateTime nowTs = ts(now);
        Optional<UUID> rotatedUser = jdbc.sql(ROTATE_SQL)
                .param("now", nowTs)
                .param("hash", tokenHash)
                .query(UUID.class)
                .optional();
        if (rotatedUser.isPresent()) {
            UUID userId = rotatedUser.get();
            String newRefresh = insertToken(userId, now);
            JwtTokenIssuer.IssuedToken access = tokenIssuer.issue(userId, role.get());
            return new RotateOutcome(new TokenPair(access, newRefresh), null);
        }
        Optional<TokenRow> existing = jdbc.sql(FIND_SQL)
                .param("hash", tokenHash)
                .query((rs, rowNum) -> new TokenRow(
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("expires_at", OffsetDateTime.class).toInstant(),
                        toInstant(rs.getObject("rotated_at", OffsetDateTime.class)),
                        toInstant(rs.getObject("revoked_at", OffsetDateTime.class))))
                .optional();
        if (existing.isPresent()) {
            TokenRow row = existing.get();
            if (row.rotatedAt() != null
                    && row.revokedAt() == null
                    && row.expiresAt().isAfter(now)
                    && now.isAfter(row.rotatedAt().plus(properties.refresh().reuseGrace()))) {
                jdbc.sql(REVOKE_ALL_SQL)
                        .param("now", nowTs)
                        .param("userId", row.userId())
                        .update();
                return new RotateOutcome(null, row.userId());
            }
        }
        return new RotateOutcome(null, null);
    }

    private String insertToken(UUID userId, Instant now) {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String hash = EmailNormalizer.sha256Hex(rawToken);
        Instant expiresAt = now.plus(properties.refresh().ttl());
        jdbc.sql(INSERT_SQL)
                .param("id", UUID.randomUUID())
                .param("userId", userId)
                .param("hash", hash)
                .param("expiresAt", ts(expiresAt))
                .param("now", ts(now))
                .update();
        return rawToken;
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant toInstant(OffsetDateTime odt) {
        return odt == null ? null : odt.toInstant();
    }

    record TokenPair(JwtTokenIssuer.IssuedToken access, String refreshToken) {}

    private record TokenRow(UUID userId, Instant expiresAt, Instant rotatedAt, Instant revokedAt) {}

    private record RotateOutcome(TokenPair tokens, UUID reusedUserId) {}
}
