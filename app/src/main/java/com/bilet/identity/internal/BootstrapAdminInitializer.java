package com.bilet.identity.internal;

import com.bilet.common.api.Role;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class BootstrapAdminInitializer implements ApplicationRunner {

    private final AppUserRepository users;
    private final JdbcClient jdbc;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;
    private final IdentityProperties properties;
    private final TransactionTemplate tx;

    BootstrapAdminInitializer(
            AppUserRepository users,
            JdbcClient jdbc,
            PasswordEncoder passwordEncoder,
            Clock clock,
            IdentityProperties properties,
            PlatformTransactionManager transactionManager
    ) {
        this.users = users;
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
        this.properties = properties;
        this.tx = new TransactionTemplate(transactionManager);
    }

    @Override
    public void run(ApplicationArguments args) {
        ensureAdmin(properties.bootstrapAdmin().email(), properties.bootstrapAdmin().password());
    }

    void ensureAdmin(String rawEmail, String rawPassword) {
        if (users.existsByRole(Role.ADMIN)) {
            return;
        }
        if (rawEmail == null || rawEmail.isBlank()) {
            throw new IllegalStateException("BOOTSTRAP_ADMIN_EMAIL is required when no ADMIN exists");
        }
        String normalizedEmail = EmailNormalizer.normalize(rawEmail);
        if (!EmailNormalizer.isValid(normalizedEmail)) {
            throw new IllegalStateException("BOOTSTRAP_ADMIN_EMAIL must be a valid email address");
        }
        if (rawPassword == null || rawPassword.isBlank()) {
            throw new IllegalStateException("BOOTSTRAP_ADMIN_PASSWORD is required when no ADMIN exists");
        }
        if (!PasswordPolicy.isValid(rawPassword)) {
            throw new IllegalStateException("BOOTSTRAP_ADMIN_PASSWORD must be 8 characters to 72 UTF-8 bytes");
        }

        String passwordHash = passwordEncoder.encode(rawPassword);
        tx.executeWithoutResult(status -> {
            if (users.existsByRole(Role.ADMIN)) {
                return;
            }
            int inserted = jdbc.sql(
                            "INSERT INTO app_user (id, email, password_hash, role, created_at) "
                                    + "VALUES (:id, :email, :hash, 'ADMIN', :now) "
                                    + "ON CONFLICT (email) DO NOTHING")
                    .param("id", UUID.randomUUID())
                    .param("email", normalizedEmail)
                    .param("hash", passwordHash)
                    .param("now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                    .update();
            if (inserted == 0) {
                String existingRole = jdbc.sql("SELECT role FROM app_user WHERE email = :email")
                        .param("email", normalizedEmail)
                        .query(String.class)
                        .optional()
                        .orElse(null);
                if (!Role.ADMIN.name().equals(existingRole)) {
                    throw new IllegalStateException("BOOTSTRAP_ADMIN_EMAIL is already registered as USER");
                }
            }
        });
    }
}
