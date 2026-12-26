package com.bilet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient.ApiResponse;
import com.bilet.support.IntegrationTest;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("http")
class IdentityRefreshHttpIT extends IntegrationTest {

    @Test
    void giris_cerezi_bayraklarla_gelir_ve_basarisiz_giriste_cerez_yok() {
        var u1 = testData.u1();
        var ok = login(u1.email());
        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.json().size()).isEqualTo(2);
        assertThat(ok.json().has("accessToken")).isTrue();
        assertThat(ok.json().has("expiresAt")).isTrue();

        String setCookie = ok.header("Set-Cookie");
        assertCookieFlags(setCookie, 604800L);
        String rt = extractRefreshToken(setCookie);
        assertThat(rt).hasSize(43).matches("[A-Za-z0-9_-]+");
        assertThat(ok.body()).doesNotContain(rt);
        assertThat(logs.contains(rt)).isFalse();

        String storedHash = jdbc.sql("SELECT token_hash FROM refresh_token WHERE user_id = :id")
                .param("id", u1.id()).query(String.class).single();
        assertThat(storedHash).isEqualTo(EmailNormalizer.sha256Hex(rt)).isNotEqualTo(rt);

        var bad = api.post("/auth/login", Map.of("email", u1.email(), "password", "yanlis-parola-1"));
        assertThat(bad.summary()).isEqualTo("401 BAD_CREDENTIALS");
        assertThat(bad.header("Set-Cookie")).isNull();
    }

    @Test
    void yenileme_yeni_access_ve_refresh_token_verir() {
        var u1 = testData.u1();
        var loginResp = login(u1.email());
        String at1 = loginResp.json().get("accessToken").asString();
        String rt1 = extractRefreshToken(loginResp.header("Set-Cookie"));

        clock.advance(Duration.ofMinutes(16));
        assertThat(api.withToken(at1).get("/admin/events").summary()).isEqualTo("401 UNAUTHENTICATED");

        var refreshed = refresh(rt1);
        assertThat(refreshed.status()).isEqualTo(200);
        assertThat(refreshed.json().size()).isEqualTo(2);
        String at2 = refreshed.json().get("accessToken").asString();
        String setCookie = refreshed.header("Set-Cookie");
        assertCookieFlags(setCookie, 604800L);
        String rt2 = extractRefreshToken(setCookie);
        assertThat(rt2).isNotEqualTo(rt1);
        assertThat(refreshed.body()).doesNotContain(rt2);
        assertThat(logs.contains(rt1)).isFalse();
        assertThat(logs.contains(rt2)).isFalse();

        assertThat(api.withToken(at2).get("/admin/events").summary()).isEqualTo("403 FORBIDDEN");
    }

    @Test
    void pencere_icinde_eski_cerez_401_alir_yeni_cerez_calisir() {
        var u1 = testData.u1();
        String rt1 = extractRefreshToken(login(u1.email()).header("Set-Cookie"));
        String rt2 = extractRefreshToken(refresh(rt1).header("Set-Cookie"));

        clock.advance(Duration.ofSeconds(5));
        var within5s = refresh(rt1);
        assertThat(within5s.summary()).isEqualTo("401 INVALID_REFRESH_TOKEN");
        assertThat(within5s.header("Set-Cookie")).isNull();

        clock.advance(Duration.ofSeconds(5));
        var atBoundary = refresh(rt1);
        assertThat(atBoundary.summary()).isEqualTo("401 INVALID_REFRESH_TOKEN");

        int revoked = jdbc.sql("SELECT count(*) FROM refresh_token WHERE user_id = :id AND revoked_at IS NOT NULL")
                .param("id", u1.id()).query(Integer.class).single();
        assertThat(revoked).isZero();
        assertThat(refresh(rt2).status()).isEqualTo(200);
    }

    @Test
    void AUTH_11_pencere_sonrasi_yeniden_kullanim_tum_oturumlari_iptal_eder() {
        var u1 = testData.u1();
        var u2 = testData.u2();
        String rtA1 = extractRefreshToken(login(u1.email()).header("Set-Cookie"));
        String rtB1 = extractRefreshToken(login(u1.email()).header("Set-Cookie"));
        String rtU2 = extractRefreshToken(login(u2.email()).header("Set-Cookie"));

        String rtA2 = extractRefreshToken(refresh(rtA1).header("Set-Cookie"));

        clock.advance(Duration.ofSeconds(11));
        var replayed = refresh(rtA1);
        assertThat(replayed.summary()).isEqualTo("401 INVALID_REFRESH_TOKEN");

        int unrevoked = jdbc.sql("SELECT count(*) FROM refresh_token WHERE user_id = :id AND revoked_at IS NULL")
                .param("id", u1.id()).query(Integer.class).single();
        assertThat(unrevoked).isZero();
        assertThat(logs.contains(u1.id().toString())).isTrue();
        assertThat(logs.contains(u1.email())).isFalse();
        assertThat(logs.contains(rtA1)).isFalse();
        assertThat(logs.contains(rtA2)).isFalse();
        assertThat(logs.contains(rtB1)).isFalse();

        assertThat(refresh(rtA2).summary()).isEqualTo("401 INVALID_REFRESH_TOKEN");
        assertThat(refresh(rtB1).summary()).isEqualTo("401 INVALID_REFRESH_TOKEN");
        assertThat(refresh(rtU2).status()).isEqualTo(200);
    }

    @Test
    void AUTH_12_gecersiz_refresh_tokenlar_ayni_401_doner() {
        var revokedUser = testData.user("revoked@test.local");
        var reusedUser = testData.user("reused@test.local");
        var deletedUser = testData.user("deleted@test.local");
        var expiredUser = testData.user("expired@test.local");

        String revokedRt = extractRefreshToken(login(revokedUser.email()).header("Set-Cookie"));
        logout(revokedRt);

        String reusedRt = extractRefreshToken(login(reusedUser.email()).header("Set-Cookie"));
        assertThat(refresh(reusedRt).status()).isEqualTo(200);

        String deletedRt = extractRefreshToken(login(deletedUser.email()).header("Set-Cookie"));
        jdbc.sql("DELETE FROM app_user WHERE id = :id").param("id", deletedUser.id()).update();

        String expiredRt = extractRefreshToken(login(expiredUser.email()).header("Set-Cookie"));

        ApiResponse missing = api.post("/auth/refresh", null);
        ApiResponse unknown = refresh("bilinmeyen-token-degeri");
        ApiResponse revoked = refresh(revokedRt);
        ApiResponse reused = refresh(reusedRt);
        ApiResponse deleted = refresh(deletedRt);

        clock.advance(Duration.ofDays(7).plusSeconds(1));
        ApiResponse expired = refresh(expiredRt);

        for (ApiResponse resp : new ApiResponse[] {missing, unknown, revoked, reused, deleted, expired}) {
            assertThat(resp.summary()).isEqualTo("401 INVALID_REFRESH_TOKEN");
            assertThat(resp.header("Content-Type")).startsWith("application/problem+json");
            assertThat(resp.header("Set-Cookie")).isNull();
            assertThat(resp.body()).isEqualTo(missing.body());
        }
    }

    @Test
    void AUTH_13_cikis_cerezsiz_ve_tekrarli_204_doner_ve_tokeni_iptal_eder() {
        var noCookie = api.post("/auth/logout", null);
        assertThat(noCookie.status()).isEqualTo(204);
        assertCookieFlags(noCookie.header("Set-Cookie"), 0L);

        var u1 = testData.u1();
        String rt = extractRefreshToken(login(u1.email()).header("Set-Cookie"));

        var first = logout(rt);
        assertThat(first.status()).isEqualTo(204);
        assertCookieFlags(first.header("Set-Cookie"), 0L);

        var second = logout(rt);
        assertThat(second.status()).isEqualTo(204);
        assertCookieFlags(second.header("Set-Cookie"), 0L);

        assertThat(refresh(rt).summary()).isEqualTo("401 INVALID_REFRESH_TOKEN");
    }

    private ApiResponse login(String email) {
        return api.post("/auth/login", Map.of("email", email, "password", "parola-12345"));
    }

    private ApiResponse refresh(String token) {
        return api.withHeader("Cookie", RefreshTokenService.COOKIE_NAME + "=" + token).post("/auth/refresh", null);
    }

    private ApiResponse logout(String token) {
        return api.withHeader("Cookie", RefreshTokenService.COOKIE_NAME + "=" + token).post("/auth/logout", null);
    }

    private static String extractRefreshToken(String setCookie) {
        assertThat(setCookie).isNotNull().startsWith(RefreshTokenService.COOKIE_NAME + "=");
        int semi = setCookie.indexOf(';');
        String pair = semi < 0 ? setCookie : setCookie.substring(0, semi);
        return pair.substring((RefreshTokenService.COOKIE_NAME + "=").length());
    }

    private static void assertCookieFlags(String setCookie, long expectedMaxAge) {
        assertThat(setCookie).isNotNull()
                .contains("Path=/api/v1/auth")
                .contains("Max-Age=" + expectedMaxAge)
                .contains("HttpOnly")
                .contains("Secure")
                .contains("SameSite=Strict");
    }
}
