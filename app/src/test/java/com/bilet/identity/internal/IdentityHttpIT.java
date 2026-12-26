package com.bilet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.bilet.common.api.Role;
import com.bilet.support.IntegrationTest;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@Tag("http")
class IdentityHttpIT extends IntegrationTest {

    @MockitoSpyBean
    private PasswordEncoder passwordEncoder;

    @Test
    void AUTH_03b_uzun_sifre_encode_cagrisina_ulasmaz() {
        var u1 = testData.u1();
        clearInvocations(passwordEncoder);

        var reg = api.post("/auth/register", Map.of("email", "uzun@x.com", "password", "a".repeat(73)));
        assertThat(reg.summary()).isEqualTo("400 VALIDATION_FAILED");
        assertThat(reg.json().get("errors").get(0).get("field").asString()).isEqualTo("password");
        verify(passwordEncoder, never()).encode(any());
        int count = jdbc.sql("SELECT count(*) FROM app_user WHERE email = 'uzun@x.com'")
                .query(Integer.class)
                .single();
        assertThat(count).isZero();

        var login = api.post("/auth/login", Map.of("email", u1.email(), "password", "x".repeat(100)));
        assertThat(login.summary()).isEqualTo("401 BAD_CREDENTIALS");
    }

    @Test
    void AUTH_04_yanlis_sifre_ile_olmayan_kullanici_ayni_cevabi_alir() {
        testData.user("var@x.com", Role.USER);
        var existing = api.post("/auth/login", Map.of("email", "var@x.com", "password", "yanlis-parola-1"));
        var missing = api.post("/auth/login", Map.of("email", "yok@x.com", "password", "yanlis-parola-1"));

        assertThat(existing.summary()).isEqualTo("401 BAD_CREDENTIALS");
        assertThat(missing.summary()).isEqualTo("401 BAD_CREDENTIALS");
        assertThat(existing.body()).isEqualTo(missing.body());
        assertThat(logs.contains("var@x.com")).isFalse();
        assertThat(logs.contains("yok@x.com")).isFalse();
        assertThat(logs.contains("yanlis-parola-1")).isFalse();
    }

    @Test
    void AUTH_05a_suresi_dolan_token() throws Exception {
        var u1 = testData.u1();
        var login1 = api.post("/auth/login", Map.of("email", u1.email(), "password", "parola-12345"));
        assertThat(login1.status()).isEqualTo(200);
        String token1 = login1.json().get("accessToken").asString();
        assertThat(logs.contains(token1)).isFalse();

        clock.advance(Duration.ofMinutes(14));
        assertThat(api.withToken(token1).get("/admin/events").summary()).isEqualTo("403 FORBIDDEN");

        clock.advance(Duration.ofMinutes(3));
        assertThat(api.withToken(token1).get("/admin/events").summary()).isEqualTo("401 UNAUTHENTICATED");

        var login2 = api.post("/auth/login", Map.of("email", u1.email(), "password", "parola-12345"));
        assertThat(login2.status()).isEqualTo(200);
        String token2 = login2.json().get("accessToken").asString();
        assertThat(SignedJWT.parse(token2).getJWTClaimsSet().getSubject())
                .isEqualTo(SignedJWT.parse(token1).getJWTClaimsSet().getSubject());
    }

    @Test
    void AUTH_06_gecersiz_token_cesitleri() throws Exception {
        var admin = testData.admin("admin@test.local");
        var login = api.post("/auth/login", Map.of("email", admin.email(), "password", "parola-12345"));
        assertThat(login.status()).isEqualTo(200);
        String validToken = login.json().get("accessToken").asString();
        var claims = SignedJWT.parse(validToken).getJWTClaimsSet();
        UUID adminId = UUID.fromString(claims.getSubject());
        Instant now = clock.instant();

        String[] parts = validToken.split("\\.");
        char firstSig = parts[2].charAt(0) == 'a' ? 'b' : 'a';
        String badSig = parts[0] + "." + parts[1] + "." + firstSig + parts[2].substring(1);

        JWTClaimsSet otherKeyClaims = new JWTClaimsSet.Builder()
                .subject(adminId.toString())
                .issuer("bilet")
                .claim("role", "ADMIN")
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(Duration.ofMinutes(60))))
                .build();
        SignedJWT wrongKeyJwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), otherKeyClaims);
        wrongKeyJwt.sign(new MACSigner("different-secret-key-at-least-32-bytes-long!".getBytes(StandardCharsets.UTF_8)));

        String expiredToken = api.signToken(adminId, Role.ADMIN, "bilet",
                now.minus(Duration.ofMinutes(62)), now.minus(Duration.ofMinutes(2)));
        String wrongIssuerToken = api.signToken(adminId, Role.ADMIN, "baska",
                now, now.plus(Duration.ofMinutes(60)));
        String algNoneHeader = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        String algNoneToken = algNoneHeader + "." + parts[1] + ".";

        for (var resp : new com.bilet.support.ApiClient.ApiResponse[] {
                api.anonymous().get("/admin/events"),
                api.withToken(badSig).get("/admin/events"),
                api.withToken(wrongKeyJwt.serialize()).get("/admin/events"),
                api.withToken(expiredToken).get("/admin/events"),
                api.withToken(algNoneToken).get("/admin/events"),
                api.withToken(wrongIssuerToken).get("/admin/events")
        }) {
            assertThat(resp.summary()).isEqualTo("401 UNAUTHENTICATED");
            assertThat(resp.header("Content-Type")).startsWith("application/problem+json");
        }

        assertThat(api.withToken(validToken).get("/admin/events").status()).isEqualTo(200);
    }

    @Test
    void AUTH_07_kayit_govdesinde_rol() throws Exception {
        var reg = api.postRaw("/auth/register",
                "{\"email\":\"a@x.com\",\"password\":\"parola-12345\",\"role\":\"ADMIN\"}");
        assertThat(reg.status()).isEqualTo(201);
        UUID userId = UUID.fromString(reg.json().get("userId").asString());

        String dbRole = jdbc.sql("SELECT role FROM app_user WHERE id = :id")
                .param("id", userId)
                .query(String.class)
                .single();
        assertThat(dbRole).isEqualTo("USER");

        var login = api.post("/auth/login", Map.of("email", "a@x.com", "password", "parola-12345"));
        assertThat(login.status()).isEqualTo(200);
        String token = login.json().get("accessToken").asString();
        assertThat(SignedJWT.parse(token).getJWTClaimsSet().getStringClaim("role")).isEqualTo("USER");

        Instant t0 = clock.instant();
        var createResp = api.withToken(token).post("/admin/events", Map.of(
                "name", "Konser",
                "venueName", "Salon",
                "startsAt", t0.plus(Duration.ofDays(10)).toString(),
                "salesOpenAt", t0.plus(Duration.ofDays(1)).toString(),
                "salesCloseAt", t0.plus(Duration.ofDays(9)).toString(),
                "maxSeatsPerUser", 6
        ));
        assertThat(createResp.summary()).isEqualTo("403 FORBIDDEN");
        assertThat(api.withToken(token).get("/admin/events").summary()).isEqualTo("403 FORBIDDEN");
        assertThat(jdbc.sql("SELECT count(*) FROM event").query(Integer.class).single()).isZero();
    }

    @Test
    void GEN_08_veritabaninin_saklayamadigi_karakter_400_doner() throws Exception {
        String body = "{\"email\":\"a\\u0000b@x.com\",\"password\":\"parola-12345\"}";

        assertThat(api.postRaw("/auth/register", body).summary()).isEqualTo("400 VALIDATION_FAILED");
        assertThat(api.postRaw("/auth/login", body).summary()).isEqualTo("400 VALIDATION_FAILED");
    }
}
