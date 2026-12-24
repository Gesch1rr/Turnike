package com.bilet.common.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.PublishGuard;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.CurrentUser;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.Role;
import com.bilet.identity.api.UserDirectory;
import com.bilet.inventory.api.InventoryApi;
import com.bilet.messaging.api.Outbox;
import com.bilet.messaging.api.ProcessedMessages;
import com.bilet.order.api.OrderPaymentApi;
import com.bilet.order.api.OrderQueryApi;
import com.bilet.ticketing.api.TicketingApi;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.lettuce.core.ClientOptions;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.MethodParameter;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;

class CommonComponentsTest {
    private static final String SECRET = "0123456789abcdef0123456789abcdef";

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void AUTH_06_jwt_secret_uzunluk_ve_dogrulama() throws Exception {
        assertThatThrownBy(() -> new JwtProperties(null, "bilet")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new JwtProperties("   ", "bilet")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new JwtProperties("short-secret-31-bytes-123456789", "bilet"))
                .isInstanceOf(IllegalStateException.class);

        JwtProperties multibyte = new JwtProperties("ş".repeat(16), "bilet");
        assertThat(multibyte.issuer()).isEqualTo("bilet");

        Instant t0 = Instant.parse("2027-06-01T12:00:00Z");
        SecurityConfiguration config = new SecurityConfiguration();
        JwtDecoder decoderAtT0 = config.jwtDecoder(new JwtProperties(SECRET, "bilet"), Clock.fixed(t0, ZoneOffset.UTC));
        JwtDecoder decoderExpired = config.jwtDecoder(
                new JwtProperties(SECRET, "bilet"),
                Clock.fixed(t0.plus(Duration.ofMinutes(62)), ZoneOffset.UTC)
        );

        UUID userId = UUID.randomUUID();
        String validToken = sign(SECRET, "bilet", userId.toString(), "ADMIN", t0, t0.plus(Duration.ofMinutes(60)));
        Jwt decoded = decoderAtT0.decode(validToken);
        assertThat(decoded.getSubject()).isEqualTo(userId.toString());

        JwtAuthenticationConverter converter = SecurityConfiguration.jwtAuthenticationConverter();
        Authentication auth = converter.convert(decoded);
        assertThat(auth.getAuthorities()).extracting("authority").contains("ROLE_ADMIN");
        assertThat(auth.getAuthorities()).extracting("authority").doesNotContain("ROLE_USER");

        assertThatThrownBy(() -> decoderExpired.decode(validToken)).isInstanceOf(JwtException.class);

        String wrongIssuer = sign(SECRET, "baska", userId.toString(), "USER", t0, t0.plus(Duration.ofMinutes(60)));
        assertThatThrownBy(() -> decoderAtT0.decode(wrongIssuer)).isInstanceOf(JwtException.class);

        String wrongKey = sign(
                "fedcba9876543210fedcba9876543210",
                "bilet",
                userId.toString(),
                "USER",
                t0,
                t0.plus(Duration.ofMinutes(60))
        );
        assertThatThrownBy(() -> decoderAtT0.decode(wrongKey)).isInstanceOf(JwtException.class);

        String algNone = "eyJhbGciOiJub25lIn0.eyJzdWIiOiJ0ZXN0IiwiaXNzIjoiYmlsZXQifQ.";
        assertThatThrownBy(() -> decoderAtT0.decode(algNone)).isInstanceOf(JwtException.class);
    }

    @Test
    void AUTH_06_current_user_cozucu() throws Exception {
        CurrentUserArgumentResolver resolver = new CurrentUserArgumentResolver();
        Method method = CommonComponentsTest.class.getDeclaredMethod("handlerWithUser", CurrentUser.class);
        MethodParameter parameter = new MethodParameter(method, 0);
        assertThat(resolver.supportsParameter(parameter)).isTrue();

        assertThatThrownBy(() -> resolver.resolveArgument(parameter, null, null, null))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).code())
                .isEqualTo(ErrorCode.UNAUTHENTICATED);

        Instant t0 = Instant.parse("2027-06-01T12:00:00Z");
        UUID userId = UUID.randomUUID();
        String token = sign(SECRET, "bilet", userId.toString(), "USER", t0, t0.plus(Duration.ofMinutes(60)));
        JwtDecoder decoder = new SecurityConfiguration()
                .jwtDecoder(new JwtProperties(SECRET, "bilet"), Clock.fixed(t0, ZoneOffset.UTC));
        Authentication auth = SecurityConfiguration.jwtAuthenticationConverter().convert(decoder.decode(token));
        SecurityContextHolder.getContext().setAuthentication(auth);

        Object resolved = resolver.resolveArgument(parameter, null, null, null);
        assertThat(resolved).isEqualTo(new CurrentUser(userId, Role.USER));
    }

    @Test
    void AUTH_08_rate_limiter_davranisi() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        RedisRateLimiter limiter = new RedisRateLimiter(redis, metrics, new RateLimitProperties(true));

        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>any(), eq(List.of("rate:login:u1")), eq("60000"), eq("5")))
                .thenReturn(0L);
        limiter.check("login:u1", 5, Duration.ofMinutes(1));

        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>any(), eq(List.of("rate:login:u1")), eq("60000"), eq("5")))
                .thenReturn(1_200L);
        assertThatThrownBy(() -> limiter.check("login:u1", 5, Duration.ofMinutes(1)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.code()).isEqualTo(ErrorCode.RATE_LIMITED);
                    assertThat(apiEx.retryAfter()).isEqualTo(Duration.ofSeconds(2));
                });

        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>any(), anyList(), any(), any()))
                .thenThrow(new RedisConnectionFailureException("down"));
        limiter.check("login:u1", 5, Duration.ofMinutes(1));
        assertThat(metrics.counter("ratelimit.bypassed").count()).isEqualTo(1.0);

        StringRedisTemplate disabledRedis = mock(StringRedisTemplate.class);
        RedisRateLimiter disabled = new RedisRateLimiter(disabledRedis, metrics, new RateLimitProperties(false));
        disabled.check("login:u1", 5, Duration.ofMinutes(1));
        verifyNoInteractions(disabledRedis);
    }

    @Test
    void GEN_05_lettuce_reject_commands_ve_fallback_beanler() {
        ClientOptions.Builder builder = ClientOptions.builder();
        new RedisConfiguration().lettuceClientOptionsBuilderCustomizer().customize(builder);
        assertThat(builder.build().getDisconnectedBehavior())
                .isEqualTo(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS);

        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.scan("com.bilet.bootstrap");
            ctx.refresh();

            assertThatThrownBy(() -> ctx.getBean(Outbox.class).append(null, null))
                    .isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> ctx.getBean(ProcessedMessages.class).markIfNew("c", UUID.randomUUID()))
                    .isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> ctx.getBean(UserDirectory.class).emailOf(UUID.randomUUID()))
                    .isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> ctx.getBean(CatalogApi.class).get(UUID.randomUUID()))
                    .isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> ctx.getBean(PublishGuard.class).check(UUID.randomUUID()))
                    .isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> ctx.getBean(InventoryApi.class).lockHold(UUID.randomUUID(), UUID.randomUUID()))
                    .isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> ctx.getBean(TicketingApi.class).findByOrder(UUID.randomUUID()))
                    .isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> ctx.getBean(OrderPaymentApi.class).lock(UUID.randomUUID()))
                    .isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> ctx.getBean(OrderQueryApi.class).get(UUID.randomUUID()))
                    .isInstanceOf(UnsupportedOperationException.class);
        }

        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.scan("com.bilet.bootstrap");
            ctx.registerBean("realUserDirectory", UserDirectory.class, () -> id -> "real@example.com");
            ctx.refresh();

            assertThat(ctx.getBean(UserDirectory.class).emailOf(UUID.randomUUID())).isEqualTo("real@example.com");
        }
    }

    private static String sign(String secret, String issuer, String sub, String role, Instant iat, Instant exp)
            throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject(sub)
                .claim("role", role)
                .issueTime(Date.from(iat))
                .expirationTime(Date.from(exp))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }

    void handlerWithUser(CurrentUser user) {}
}
