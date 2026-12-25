package com.bilet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.Role;
import com.bilet.identity.api.UserDirectory;
import com.bilet.support.IntegrationTest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

@Tag("db")
class IdentityDbIT extends IntegrationTest {

    @Autowired
    private BootstrapAdminInitializer bootstrapAdmin;

    @Autowired
    private UserDirectory userDirectory;

    @Test
    void AUTH_01a_ayni_eposta_farkli_yazim() {
        var first = api.post("/auth/register", Map.of("email", "Ali@X.com", "password", "parola-12345"));
        assertThat(first.status()).isEqualTo(201);
        UUID userId = UUID.fromString(first.json().get("userId").asString());

        String storedEmail = jdbc.sql("SELECT email FROM app_user WHERE id = :id")
                .param("id", userId)
                .query(String.class)
                .single();
        assertThat(storedEmail).isEqualTo("ali@x.com");
        assertThat(userDirectory.emailOf(userId)).isEqualTo("ali@x.com");

        var second = api.post("/auth/register", Map.of("email", " ali@x.com ", "password", "parola-12345"));
        assertThat(second.summary()).isEqualTo("409 EMAIL_TAKEN");

        int count = jdbc.sql("SELECT count(*) FROM app_user").query(Integer.class).single();
        assertThat(count).isEqualTo(1);

        var login = api.post("/auth/login", Map.of("email", "ALI@X.COM", "password", "parola-12345"));
        assertThat(login.status()).isEqualTo(200);
        assertThat(login.json().get("accessToken").asString()).isNotBlank();
    }

    @Test
    void AUTH_09b_sistemde_admin_varken_acilis() {
        UUID adminId = UUID.randomUUID();
        String oldHash = new BCryptPasswordEncoder(4).encode("eski-parola-1");
        jdbc.sql("INSERT INTO app_user (id, email, password_hash, role, created_at) "
                        + "VALUES (:id, :email, :hash, 'ADMIN', :now)")
                .param("id", adminId)
                .param("email", "admin@test.local")
                .param("hash", oldHash)
                .param("now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .update();

        bootstrapAdmin.ensureAdmin("", "");
        bootstrapAdmin.ensureAdmin("admin@test.local", "yeni-parola-1");

        String currentHash = jdbc.sql("SELECT password_hash FROM app_user WHERE id = :id")
                .param("id", adminId)
                .query(String.class)
                .single();
        assertThat(currentHash).isEqualTo(oldHash);

        assertThat(api.post("/auth/login", Map.of("email", "admin@test.local", "password", "eski-parola-1")).status())
                .isEqualTo(200);
        assertThat(api.post("/auth/login", Map.of("email", "admin@test.local", "password", "yeni-parola-1")).summary())
                .isEqualTo("401 BAD_CREDENTIALS");
    }

    @Test
    void AUTH_09c_acilisin_durdugu_iki_durum() {
        testData.user("admin@test.local", Role.USER);
        assertThatThrownBy(() -> bootstrapAdmin.ensureAdmin("admin@test.local", "gizli-parola-99"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("BOOTSTRAP_ADMIN_EMAIL")
                .message()
                .doesNotContain("gizli-parola-99");
        String role = jdbc.sql("SELECT role FROM app_user WHERE email = 'admin@test.local'")
                .query(String.class)
                .single();
        assertThat(role).isEqualTo("USER");

        jdbcTemplate.execute("TRUNCATE TABLE app_user CASCADE");
        assertThatThrownBy(() -> bootstrapAdmin.ensureAdmin("admin@test.local", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("BOOTSTRAP_ADMIN_PASSWORD");
    }

    @Test
    void GEN_10_bilinmeyen_kullanici_not_found() {
        assertThatThrownBy(() -> userDirectory.emailOf(UUID.randomUUID()))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).code())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }
}
