package com.bilet.identity.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.InvalidField;
import com.bilet.common.api.Role;
import com.bilet.identity.api.UserDirectory;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class AuthService implements UserDirectory {

    private final AppUserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenIssuer tokenIssuer;
    private final RefreshTokenService refreshTokens;
    private final Clock clock;
    private final TransactionTemplate tx;

    AuthService(
            AppUserRepository users,
            PasswordEncoder passwordEncoder,
            JwtTokenIssuer tokenIssuer,
            RefreshTokenService refreshTokens,
            Clock clock,
            PlatformTransactionManager transactionManager
    ) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.tokenIssuer = tokenIssuer;
        this.refreshTokens = refreshTokens;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
    }

    UUID register(String rawEmail, String rawPassword) {
        String normalizedEmail = EmailNormalizer.normalize(rawEmail);
        List<InvalidField> errors = new ArrayList<>();
        if (!EmailNormalizer.isValid(normalizedEmail)) {
            errors.add(new InvalidField("email", "invalid email"));
        }
        if (!PasswordPolicy.isValid(rawPassword)) {
            errors.add(new InvalidField("password", "must be 8 characters to 72 UTF-8 bytes"));
        }
        if (!errors.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, Map.of("errors", List.copyOf(errors)));
        }

        String passwordHash = passwordEncoder.encode(rawPassword);
        UUID userId = UUID.randomUUID();
        try {
            tx.executeWithoutResult(status ->
                    users.saveAndFlush(new AppUser(userId, normalizedEmail, passwordHash, Role.USER, clock.instant())));
            return userId;
        } catch (DataIntegrityViolationException ex) {
            if (isUniqueViolation(ex)) {
                throw new ApiException(ErrorCode.EMAIL_TAKEN);
            }
            throw ex;
        }
    }

    RefreshTokenService.TokenPair login(String rawEmail, String rawPassword) {
        String normalizedEmail = EmailNormalizer.normalize(rawEmail);
        List<InvalidField> errors = new ArrayList<>();
        if (normalizedEmail.isEmpty()) {
            errors.add(new InvalidField("email", "required"));
        }
        if (rawPassword == null || rawPassword.isEmpty()) {
            errors.add(new InvalidField("password", "required"));
        }
        if (!errors.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, Map.of("errors", List.copyOf(errors)));
        }

        if (!PasswordPolicy.withinBcryptLimit(rawPassword)) {
            throw new ApiException(ErrorCode.BAD_CREDENTIALS);
        }

        AppUser user = users.findByEmail(normalizedEmail)
                .orElseThrow(() -> new ApiException(ErrorCode.BAD_CREDENTIALS));
        if (!passwordEncoder.matches(rawPassword, user.passwordHash())) {
            throw new ApiException(ErrorCode.BAD_CREDENTIALS);
        }
        JwtTokenIssuer.IssuedToken access = tokenIssuer.issue(user.id(), user.role());
        String refresh = refreshTokens.issue(user.id());
        return new RefreshTokenService.TokenPair(access, refresh);
    }

    @Override
    public String emailOf(UUID userId) {
        return users.findById(userId)
                .map(AppUser::email)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }

    private static boolean isUniqueViolation(Throwable ex) {
        Throwable cur = ex;
        int depth = 0;
        while (cur != null && depth++ < 32) {
            if (cur instanceof SQLException sqlEx) {
                SQLException next = sqlEx;
                int sqlDepth = 0;
                while (next != null && sqlDepth++ < 16) {
                    if ("23505".equals(next.getSQLState())) {
                        return true;
                    }
                    next = next.getNextException();
                }
            }
            cur = cur.getCause();
        }
        return false;
    }
}
